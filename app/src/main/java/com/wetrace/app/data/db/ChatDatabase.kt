package com.wetrace.app.data.db

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.wetrace.app.data.model.ArchiveStats
import com.wetrace.app.data.model.ChatMessage
import com.wetrace.app.data.model.ContactCategory
import com.wetrace.app.data.model.ContactClassifier
import com.wetrace.app.data.model.ContactSearchItem
import com.wetrace.app.data.model.ContactSearchPage
import com.wetrace.app.data.model.ConversationSummary
import com.wetrace.app.data.model.DateRange
import com.wetrace.app.data.model.ExportConversation
import com.wetrace.app.data.model.ExportQuery
import com.wetrace.app.data.model.MessageCategory
import com.wetrace.app.data.model.MessageFilter
import com.wetrace.app.data.model.MessageKind
import com.wetrace.app.data.model.SearchHit
import com.wetrace.app.data.model.SearchPage
import com.wetrace.app.util.Formatters
import java.io.File
import java.io.FileInputStream
import java.util.Locale

/**
 * 对解密后的明文副本执行只读查询。原始微信数据库不在此处被访问。
 */
class ChatDatabase(private val file: File) : AutoCloseable {
    private val db: SQLiteDatabase = SQLiteDatabase.openDatabase(
        file.absolutePath,
        null,
        SQLiteDatabase.OPEN_READONLY,
    )
    private val schema: Schema = Schema.inspect(db)
    private val bizTypes: Map<String, Int> by lazy { loadBizTypes() }
    private val conversationMeta: Map<String, ConversationMeta> by lazy { loadConversationMeta() }
    private val conversationStats: Map<String, ConversationStats> by lazy { loadConversationStats() }
    private val resolver: ContactResolver by lazy { loadResolver() }
    private val videoMeta: Map<Long, VideoMeta> by lazy { loadVideoMeta() }
    private val selfId: String? by lazy { loadSelfUsername() }
    private val contactIndex: List<ContactIndexEntry> by lazy { buildContactIndex() }
    private val contactCategoryCountsCache: Map<ContactCategory, Int> by lazy {
        contactIndex.groupingBy { it.item.category }.eachCount()
    }

    private val baseWhere: String
        get() = "${schema.showCondition} AND talker IS NOT NULL AND talker != ''"

    /** 当前微信账号自己的 wxid，用于给自己发送的消息显示头像。 */
    fun selfUsername(): String? = selfId

    fun getStats(): ArchiveStats {
        db.rawQuery(
            "SELECT COUNT(*), COUNT(DISTINCT talker), MIN(${schema.timestampExpr}), MAX(${schema.timestampExpr}) FROM message WHERE $baseWhere",
            null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) return ArchiveStats(0, 0, null, null)
            val count = cursor.getLong(0).toInt()
            val conversations = cursor.getInt(1)
            val first = if (cursor.isNull(2)) null else cursor.getLong(2)
            val last = if (cursor.isNull(3)) null else cursor.getLong(3)
            return ArchiveStats(
                messageCount = count,
                conversationCount = conversations,
                firstMessageAt = first?.let(Formatters::toEpochMillis),
                lastMessageAt = last?.let(Formatters::toEpochMillis),
            )
        }
    }

    fun getConversations(): List<ConversationSummary> {
        val rows = ArrayList<Triple<String, Int, Long>>()
        db.rawQuery(
            "SELECT talker, COUNT(*) AS cnt, MAX(${schema.timestampExpr}) AS last_ts FROM message WHERE $baseWhere GROUP BY talker",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val talker = cursor.getString(0) ?: continue
                rows += Triple(talker, cursor.getInt(1), cursor.getLong(2))
            }
        }
        return rows.mapNotNull { (talker, count, _) ->
            val last = lastMessage(talker) ?: return@mapNotNull null
            summaryFor(talker, count, last)
        }.sortedByDescending { it.lastTimestamp }
    }

    fun getConversation(talker: String): ConversationSummary? {
        if (talker.isBlank()) return null
        val count = getMessageCount(talker)
        if (count <= 0) return null
        val last = lastMessage(talker) ?: return null
        return summaryFor(talker, count, last)
    }

    fun getMessageCount(talker: String): Int {
        db.rawQuery("SELECT COUNT(*) FROM message WHERE $baseWhere AND talker = ?", arrayOf(talker)).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    /** 返回按时间升序排列的一页消息；offset 从最新消息开始计算。 */
    fun getMessages(talker: String, limit: Int, offset: Int): List<ChatMessage> {
        val result = ArrayList<ChatMessage>(limit)
        val isGroup = talker.endsWith("@chatroom")
        db.rawQuery(
            "SELECT ${schema.msgIdExpr}, type, isSend, ${schema.timestampExpr}, talker, content, ${schema.imgPathExpr} FROM message " +
                "WHERE $baseWhere AND talker = ? ORDER BY ${schema.timestampExpr} DESC, ${schema.msgIdExpr} DESC LIMIT ? OFFSET ?",
            arrayOf(talker, limit.toString(), offset.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += readMessage(cursor, cursor.getString(4) ?: talker, isGroup)
            }
        }
        result.reverse()
        return result
    }

    fun search(
        keyword: String,
        category: MessageCategory,
        dateRange: DateRange,
        limit: Int,
        offset: Int,
        now: Long = System.currentTimeMillis(),
    ): SearchPage {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return SearchPage(0, emptyList(), false)
        val filter = MessageFilter(keyword = trimmed, category = category, dateRange = dateRange)
        val (where, args) = buildWhere(filter, now)
        val total = db.rawQuery("SELECT COUNT(*) FROM message WHERE $where", args.toTypedArray()).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
        val hits = ArrayList<SearchHit>()
        db.rawQuery(
            "SELECT ${schema.msgIdExpr}, type, isSend, ${schema.timestampExpr}, talker, content, ${schema.imgPathExpr} FROM message " +
                "WHERE $where ORDER BY ${schema.timestampExpr} DESC, ${schema.msgIdExpr} DESC LIMIT ? OFFSET ?",
            (args + listOf(limit.toString(), offset.toString())).toTypedArray(),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val talker = cursor.getString(4) ?: continue
                val isGroup = talker.endsWith("@chatroom")
                val message = readMessage(cursor, talker, isGroup)
                hits += SearchHit(
                    conversationName = resolver.conversationName(talker),
                    talker = talker,
                    isGroup = isGroup,
                    message = message,
                )
            }
        }
        return SearchPage(total = total, items = hits, hasMore = offset + hits.size < total)
    }

    /** 全量可检索联系人的分类数量（用户 / 群聊 / 公众号 / 服务号 / 其他）。 */
    fun getContactCategoryCounts(): Map<ContactCategory, Int> = contactCategoryCountsCache

    /**
     * 在 rcontact / bizinfo 与已有会话中检索联系人。
     * 匹配备注、昵称、微信号、用户名与拼音，按匹配程度与会话活跃度排序。
     */
    fun searchContacts(
        keyword: String,
        category: ContactCategory? = null,
        limit: Int,
        offset: Int,
    ): ContactSearchPage {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return ContactSearchPage(0, emptyList(), false, emptyMap())
        val lower = trimmed.lowercase(Locale.ROOT)
        val matched = ArrayList<Pair<ContactIndexEntry, Int>>()
        val counts = HashMap<ContactCategory, Int>()
        for (entry in contactIndex) {
            if (!entry.searchableText.contains(lower)) continue
            val item = entry.item
            val rank = when {
                item.displayName.equals(trimmed, ignoreCase = true) || item.alias.equals(trimmed, ignoreCase = true) -> 0
                entry.nameKeys.startsWith(lower) || item.username.lowercase(Locale.ROOT).startsWith(lower) -> 1
                entry.nameKeys.contains(lower) -> 2
                else -> 3
            }
            counts[item.category] = (counts[item.category] ?: 0) + 1
            if (category == null || item.category == category) matched += entry to rank
        }
        matched.sortWith(
            compareBy<Pair<ContactIndexEntry, Int>> { it.second }
                .thenByDescending { it.first.item.hasConversation }
                .thenByDescending { it.first.item.lastTimestamp ?: 0L }
                .thenBy { it.first.item.displayName },
        )
        val page = matched.drop(offset).take(limit).map { it.first.item }
        return ContactSearchPage(
            total = matched.size,
            items = page,
            hasMore = offset + page.size < matched.size,
            counts = counts,
        )
    }

    fun resolveExportConversations(query: ExportQuery, now: Long = System.currentTimeMillis()): List<ExportConversation> {
        val filter = MessageFilter(keyword = query.keyword, category = query.category, dateRange = query.dateRange)
        val candidates: List<ConversationSummary> = if (query.talkers != null) {
            query.talkers.distinct().mapNotNull { getConversation(it) }
        } else {
            getConversations()
        }
        return candidates.mapNotNull { summary ->
            val count = countMessages(summary.talker, filter, now)
            if (count <= 0) null else ExportConversation(
                talker = summary.talker,
                displayName = summary.displayName,
                isGroup = summary.isGroup,
                messageCount = count,
                lastTimestamp = summary.lastTimestamp,
                lastPreview = summary.lastPreview,
            )
        }
    }

    fun countMessages(talker: String, filter: MessageFilter, now: Long = System.currentTimeMillis()): Int {
        val (where, args) = buildWhere(filter, now, extraTalker = talker)
        db.rawQuery("SELECT COUNT(*) FROM message WHERE $where", args.toTypedArray()).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    /** 按时间升序逐条输出某个会话的消息，供导出器流式写入，避免一次性载入大列表。 */
    fun forEachMessage(
        talker: String,
        filter: MessageFilter,
        now: Long = System.currentTimeMillis(),
        block: (ChatMessage) -> Unit,
    ) {
        val (sql, args) = orderedMessageQuery(talker, filter, now)
        val isGroup = talker.endsWith("@chatroom")
        db.rawQuery(sql, args).use { cursor ->
            while (cursor.moveToNext()) {
                block(readMessage(cursor, talker, isGroup))
            }
        }
    }

    /**
     * 与 [forEachMessage] 相同，但回调可挂起（导出时按需读取头像等异步资源）。
     * Cursor.use 为内联函数，可在其中安全调用挂起函数。
     */
    suspend fun forEachMessageAwait(
        talker: String,
        filter: MessageFilter,
        now: Long = System.currentTimeMillis(),
        block: suspend (ChatMessage) -> Unit,
    ) {
        val (sql, args) = orderedMessageQuery(talker, filter, now)
        val isGroup = talker.endsWith("@chatroom")
        db.rawQuery(sql, args).use { cursor ->
            while (cursor.moveToNext()) {
                block(readMessage(cursor, talker, isGroup))
            }
        }
    }

    private fun orderedMessageQuery(
        talker: String,
        filter: MessageFilter,
        now: Long,
    ): Pair<String, Array<String>> {
        val (where, args) = buildWhere(filter, now, extraTalker = talker)
        val limit = filter.limit
        val limitSql = if (limit != null) {
            args += limit.coerceAtLeast(0).toString()
            " LIMIT ?"
        } else {
            ""
        }
        val sql = "SELECT ${schema.msgIdExpr}, type, isSend, ${schema.timestampExpr}, talker, content, ${schema.imgPathExpr} FROM message " +
            "WHERE $where ORDER BY ${schema.timestampExpr} ASC, ${schema.msgIdExpr} ASC$limitSql"
        return sql to args.toTypedArray()
    }

    /**
     * 定位某条消息在当前会话中的位置：返回比它更新的消息条数（0 表示它就是最新一条）。
     * 用于搜索结果进入会话时加载目标消息所在的分页窗口；找不到该消息时返回 null。
     */
    fun locateMessageOffset(talker: String, messageId: Long): Int? {
        val ts = db.rawQuery(
            "SELECT ${schema.timestampExpr} FROM message WHERE $baseWhere AND talker = ? AND ${schema.msgIdExpr} = ? LIMIT 1",
            arrayOf(talker, messageId.toString()),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null } ?: return null
        db.rawQuery(
            "SELECT COUNT(*) FROM message WHERE $baseWhere AND talker = ? AND " +
                "(${schema.timestampExpr} > ? OR (${schema.timestampExpr} = ? AND ${schema.msgIdExpr} > ?))",
            arrayOf(talker, ts.toString(), ts.toString(), messageId.toString()),
        ).use { cursor -> return if (cursor.moveToFirst()) cursor.getInt(0) else null }
    }

    override fun close() {
        db.close()
    }

    private fun buildWhere(
        filter: MessageFilter,
        now: Long,
        extraTalker: String? = null,
    ): Pair<String, MutableList<String>> {
        val clauses = ArrayList<String>()
        val args = ArrayList<String>()
        clauses += baseWhere
        if (extraTalker != null) {
            clauses += "talker = ?"
            args += extraTalker
        }
        if (!filter.keyword.isNullOrBlank()) {
            clauses += "content LIKE ? ESCAPE '\\'"
            args += "%${escapeLike(filter.keyword.trim())}%"
        }
        val category = filter.category
        if (category != MessageCategory.ALL) {
            val placeholders = category.sqlTypes.joinToString(",") { "?" }
            clauses += if (category.exclude) {
                "(type & 65535) NOT IN ($placeholders)"
            } else {
                "(type & 65535) IN ($placeholders)"
            }
            category.sqlTypes.forEach { args += it.toString() }
        }
        filter.dateRange.startMillis(now)?.let { startMillis ->
            clauses += "${schema.timestampExpr} >= ?"
            // 旧版时间列为秒，微信 8.0.80 的 createTime 为毫秒。
            args += (if (schema.timestampIsMillis) startMillis else startMillis / 1000L).toString()
        }
        filter.dateRange.endMillisExclusive()?.let { endMillis ->
            clauses += "${schema.timestampExpr} < ?"
            args += (if (schema.timestampIsMillis) endMillis else endMillis / 1000L).toString()
        }
        return clauses.joinToString(" AND ") to args
    }

    private fun lastMessage(talker: String): ChatMessage? {
        val isGroup = talker.endsWith("@chatroom")
        db.rawQuery(
            "SELECT ${schema.msgIdExpr}, type, isSend, ${schema.timestampExpr}, talker, content, ${schema.imgPathExpr} FROM message " +
                "WHERE $baseWhere AND talker = ? ORDER BY ${schema.timestampExpr} DESC, ${schema.msgIdExpr} DESC LIMIT 1",
            arrayOf(talker),
        ).use { cursor ->
            return if (cursor.moveToNext()) readMessage(cursor, talker, isGroup) else null
        }
    }

    private fun summaryFor(talker: String, count: Int, last: ChatMessage): ConversationSummary {
        val isGroup = talker.endsWith("@chatroom")
        val single = last.text.replace(Regex("\\s+"), " ").trim()
        val preview = if (isGroup && !last.isSend && last.kind != MessageKind.SYSTEM) {
            "${last.senderName}: $single"
        } else {
            single
        }
        return ConversationSummary(
            talker = talker,
            displayName = resolver.conversationName(talker),
            messageCount = count,
            lastTimestamp = last.timestamp,
            lastPreview = preview.take(140),
            lastType = last.type,
            lastIsSend = last.isSend,
            isGroup = isGroup,
            unreadCount = conversationMeta[talker]?.unread ?: 0,
            category = resolver.categoryFor(talker),
        )
    }

    private fun readMessage(cursor: Cursor, talker: String, isGroup: Boolean): ChatMessage {
        val id = cursor.getLong(0)
        val type = MessageParser.normalizeType(cursor.getInt(1))
        // 仅 isSend = 1 表示自己发送；0 为对方，2 为通话记录等系统事件。
        val isSend = cursor.getInt(2) == 1
        val timestamp = Formatters.toEpochMillis(cursor.getLong(3))
        val raw = cursor.getString(5) ?: ""
        val imgPath = if (cursor.columnCount > 6) cursor.getString(6) else null
        val (senderId, body) = MessageParser.splitGroupSender(talker, isSend, type, raw)
        val parsed = MessageParser.parse(type, body, imgPath)
        val parsedVideo = parsed.video
        val video = parsedVideo?.let { info ->
            val meta = videoMeta[id]
            if (meta == null) info else info.copy(
                fileName = info.fileName.ifBlank { meta.fileName },
                durationSeconds = if (info.durationSeconds > 0) info.durationSeconds else meta.durationSeconds,
                thumbName = info.thumbName?.takeIf { it.isNotBlank() } ?: meta.fileName,
            )
        }
        val originalDuration = parsedVideo?.durationSeconds ?: 0
        val text = if (video != null && video.durationSeconds != originalDuration) {
            when {
                video.durationSeconds <= 0 -> "[视频]"
                video.durationSeconds >= 60 -> String.format(java.util.Locale.US, "[视频 %d:%02d]", video.durationSeconds / 60, video.durationSeconds % 60)
                else -> "[视频 ${video.durationSeconds}″]"
            }
        } else {
            parsed.text
        }
        val senderName = when {
            isSend -> "我"
            parsed.kind == MessageKind.SYSTEM -> "系统"
            isGroup -> if (senderId != null) resolver.nameFor(senderId) else "群成员"
            else -> resolver.nameFor(talker)
        }
        return ChatMessage(
            id = id,
            talker = talker,
            type = type,
            isSend = isSend,
            timestamp = timestamp,
            senderId = senderId,
            senderName = senderName,
            rawContent = body,
            text = text,
            kind = parsed.kind,
            image = parsed.image,
            voice = parsed.voice,
            video = video,
            sticker = parsed.sticker,
            app = parsed.app,
        )
    }

    private fun loadVideoMeta(): Map<Long, VideoMeta> {
        if (!Schema.tableExists(db, "videoinfo2")) return emptyMap()
        val cols = Schema.columns(db, "videoinfo2")
        val localId = Schema.actualName(cols, "msglocalid") ?: return emptyMap()
        val length = Schema.actualName(cols, "videolength")
        val name = Schema.actualName(cols, "filename")
        val result = HashMap<Long, VideoMeta>()
        db.rawQuery(
            "SELECT ${ident(localId)}, ${length?.let(::ident) ?: "0"}, ${name?.let(::ident) ?: "NULL"} FROM ${ident("videoinfo2")}",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                if (id <= 0) continue
                result[id] = VideoMeta(
                    durationSeconds = cursor.getInt(1),
                    fileName = cursor.getString(2)?.trim().orEmpty(),
                )
            }
        }
        return result
    }

    private fun loadSelfUsername(): String? {
        if (!Schema.tableExists(db, "userinfo")) return null
        val cols = Schema.columns(db, "userinfo")
        val idCol = Schema.actualName(cols, "id") ?: return null
        val typeCol = Schema.actualName(cols, "type") ?: return null
        val valueCol = Schema.actualName(cols, "value") ?: return null
        db.rawQuery(
            "SELECT ${ident(valueCol)} FROM ${ident("userinfo")} WHERE ${ident(idCol)} = 2 AND ${ident(typeCol)} = 3 LIMIT 1",
            null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            val value = cursor.getString(0)?.trim().orEmpty()
            return value.takeIf { it.isNotBlank() && it.length <= 80 && !it.contains(' ') }
        }
    }

    /**
     * 表情缓存解密密钥：`EmojiInfo` 表中 `catalog = 153` 的记录保存了本机表情加密口令
     * （md5 字符串，前 16 位 ASCII 字符即 AES-128 密钥，实测与 md5(IMEI) 一致）。
     */
    fun emojiKey(): String? {
        if (!Schema.tableExists(db, "EmojiInfo")) return null
        val cols = Schema.columns(db, "EmojiInfo")
        val md5Col = Schema.actualName(cols, "md5") ?: return null
        val catalogCol = Schema.actualName(cols, "catalog") ?: return null
        return runCatching {
            db.rawQuery(
                "SELECT ${ident(md5Col)} FROM ${ident("EmojiInfo")} WHERE ${ident(catalogCol)} = 153 LIMIT 1",
                null,
            ).use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                cursor.getString(0)?.trim()?.takeIf { it.length >= 16 }
            }
        }.getOrNull()
    }

    private data class VideoMeta(val durationSeconds: Int, val fileName: String)

    private data class ConversationMeta(val unread: Int)

    private data class ConversationStats(val messageCount: Int, val lastTimestamp: Long)

    private data class ContactIndexEntry(
        val item: ContactSearchItem,
        val searchableText: String,
        val nameKeys: String,
    )

    private fun loadConversationMeta(): Map<String, ConversationMeta> {
        if (!Schema.tableExists(db, "rconversation")) return emptyMap()
        val cols = Schema.columns(db, "rconversation")
        val userCol = Schema.actualName(cols, "username") ?: return emptyMap()
        val unreadCol = Schema.actualName(cols, "unReadCount")
        val muteCol = Schema.actualName(cols, "unReadMuteCount")
        val result = HashMap<String, ConversationMeta>()
        runCatching {
            db.rawQuery(
                "SELECT ${ident(userCol)}, ${unreadCol?.let(::ident) ?: "0"}, ${muteCol?.let(::ident) ?: "0"} " +
                    "FROM ${ident("rconversation")}",
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val user = cursor.getString(0) ?: continue
                    val unread = cursor.getInt(1).coerceAtLeast(0) + cursor.getInt(2).coerceAtLeast(0)
                    if (unread > 0) result[user] = ConversationMeta(unread)
                }
            }
        }
        return result
    }

    private fun loadBizTypes(): Map<String, Int> {
        if (!Schema.tableExists(db, "bizinfo")) return emptyMap()
        val cols = Schema.columns(db, "bizinfo")
        val userCol = Schema.actualName(cols, "username") ?: return emptyMap()
        val typeCol = Schema.actualName(cols, "type") ?: return emptyMap()
        val result = HashMap<String, Int>()
        runCatching {
            db.rawQuery("SELECT ${ident(userCol)}, ${ident(typeCol)} FROM ${ident("bizinfo")}", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val user = cursor.getString(0) ?: continue
                    result[user] = cursor.getInt(1)
                }
            }
        }
        return result
    }

    private fun loadConversationStats(): Map<String, ConversationStats> {
        val result = HashMap<String, ConversationStats>()
        db.rawQuery(
            "SELECT talker, COUNT(*), MAX(${schema.timestampExpr}) FROM message WHERE $baseWhere GROUP BY talker",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val talker = cursor.getString(0) ?: continue
                result[talker] = ConversationStats(
                    messageCount = cursor.getInt(1),
                    lastTimestamp = Formatters.toEpochMillis(cursor.getLong(2)),
                )
            }
        }
        return result
    }

    private fun buildContactIndex(): List<ContactIndexEntry> {
        val stats = conversationStats
        val seen = HashSet<String>()
        val result = ArrayList<ContactIndexEntry>(resolver.contacts().size + 8)
        for ((username, contact) in resolver.contacts()) {
            if (contact.deleted) continue
            val baseName = contact.remark.ifBlank { contact.nickname.ifBlank { contact.alias } }
            val stat = stats[username]
            if (baseName.isBlank() && stat == null) continue
            val resolvedName = baseName.ifBlank { resolver.conversationName(username) }
            if (resolvedName.isBlank()) continue
            val category = resolver.categoryFor(username)
            val item = ContactSearchItem(
                username = username,
                displayName = resolvedName,
                nickname = contact.nickname,
                remark = contact.remark,
                alias = contact.alias,
                category = category,
                messageCount = stat?.messageCount ?: 0,
                unreadCount = conversationMeta[username]?.unread ?: 0,
                lastTimestamp = stat?.lastTimestamp,
            )
            val nameKeys = buildString {
                append(contact.remark).append(' ')
                append(contact.nickname).append(' ')
                append(contact.alias).append(' ')
                append(resolvedName)
            }.lowercase(Locale.ROOT)
            val searchable = buildString {
                append(nameKeys).append(' ')
                append(username).append(' ')
                append(contact.pinyin)
            }.lowercase(Locale.ROOT)
            result += ContactIndexEntry(item, searchable, nameKeys)
            seen += username
        }
        // 少数会话对象（如新版微信客服 @kefu.openim）不在 rcontact 中，仍允许被搜到。
        for ((username, stat) in stats) {
            if (username in seen) continue
            val display = resolver.conversationName(username)
            val item = ContactSearchItem(
                username = username,
                displayName = display,
                category = resolver.categoryFor(username),
                messageCount = stat.messageCount,
                unreadCount = conversationMeta[username]?.unread ?: 0,
                lastTimestamp = stat.lastTimestamp,
            )
            val nameKeys = display.lowercase(Locale.ROOT)
            result += ContactIndexEntry(item, "$nameKeys ${username.lowercase(Locale.ROOT)}", nameKeys)
        }
        return result
    }

    private fun loadResolver(): ContactResolver {
        val contacts = HashMap<String, Contact>()
        if (Schema.tableExists(db, "rcontact")) {
            val cols = Schema.columns(db, "rcontact")
            val username = Schema.actualName(cols, "username")
            if (username != null) {
                val nickname = Schema.actualName(cols, "nickname")
                val remark = Schema.actualName(cols, "conRemark")
                val alias = Schema.actualName(cols, "alias")
                val type = Schema.actualName(cols, "type")
                val verifyFlag = Schema.actualName(cols, "verifyFlag")
                val deleteFlag = Schema.actualName(cols, "deleteFlag")
                val pinyinCols = listOf("quanPin", "pyInitial", "conRemarkPYFull", "conRemarkPYShort")
                    .mapNotNull { Schema.actualName(cols, it) }
                val pinyinSql = if (pinyinCols.isEmpty()) {
                    "NULL"
                } else {
                    pinyinCols.joinToString(" || ' ' || ") { ident(it) }
                }
                val sql = "SELECT ${ident(username)}, ${nickname?.let(::ident) ?: "NULL"}, " +
                    "${remark?.let(::ident) ?: "NULL"}, ${alias?.let(::ident) ?: "NULL"}, " +
                    "${type?.let(::ident) ?: "0"}, ${verifyFlag?.let(::ident) ?: "0"}, " +
                    "${deleteFlag?.let(::ident) ?: "0"}, $pinyinSql FROM ${ident("rcontact")}"
                db.rawQuery(sql, null).use { cursor ->
                    while (cursor.moveToNext()) {
                        val user = cursor.getString(0) ?: continue
                        contacts[user] = Contact(
                            nickname = cursor.getString(1)?.trim().orEmpty(),
                            remark = cursor.getString(2)?.trim().orEmpty(),
                            alias = cursor.getString(3)?.trim().orEmpty(),
                            type = cursor.getInt(4),
                            verifyFlag = cursor.getInt(5),
                            deleted = cursor.getInt(6) != 0,
                            pinyin = cursor.getString(7)?.trim().orEmpty(),
                        )
                    }
                }
            }
        }

        val roomNames = HashMap<String, String>()
        if (Schema.tableExists(db, "chatroom")) {
            val cols = Schema.columns(db, "chatroom")
            val roomCol = Schema.actualName(cols, "chatroomname")
            val displayCol = Schema.actualName(cols, "displayname")
            if (roomCol != null && displayCol != null) {
                db.rawQuery("SELECT ${ident(roomCol)}, ${ident(displayCol)} FROM ${ident("chatroom")}", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        val raw = cursor.getString(1) ?: continue
                        roomNames.putAll(parseChatroomDisplayNames(raw))
                    }
                }
            }
        }
        return ContactResolver(contacts, roomNames, bizTypes)
    }

    private data class Contact(
        val nickname: String,
        val remark: String,
        val alias: String,
        val type: Int = 0,
        val verifyFlag: Int = 0,
        val deleted: Boolean = false,
        val pinyin: String = "",
    )

    private class ContactResolver(
        private val contacts: Map<String, Contact>,
        private val roomNames: Map<String, String>,
        private val bizTypes: Map<String, Int>,
    ) {
        fun contacts(): Map<String, Contact> = contacts

        fun categoryFor(username: String): ContactCategory {
            val contact = contacts[username]
            return ContactClassifier.classify(
                username = username,
                contactType = contact?.type ?: 0,
                verifyFlag = contact?.verifyFlag ?: 0,
                bizType = bizTypes[username],
            )
        }

        fun nameFor(username: String?): String {
            if (username.isNullOrBlank()) return "未知联系人"
            contacts[username]?.let { contact ->
                val best = contact.remark.ifBlank { contact.nickname.ifBlank { contact.alias } }
                if (best.isNotBlank()) return best
            }
            roomNames[username]?.takeIf { it.isNotBlank() }?.let { return it }
            return username
        }

        fun conversationName(talker: String): String {
            contacts[talker]?.let { contact ->
                val best = contact.remark.ifBlank { contact.nickname.ifBlank { contact.alias } }
                if (best.isNotBlank()) return best
            }
            if (talker == "filehelper") return "文件传输助手"
            if (talker.endsWith("@chatroom")) return "群聊 ${talker.substringBefore('@').take(8)}"
            if (talker.endsWith("@kefu.openim") || talker.endsWith("@openim")) {
                return "微信客服 ${talker.substringBefore('@').takeLast(4)}"
            }
            return talker
        }
    }

    private class Schema(
        val msgIdExpr: String,
        val timestampExpr: String,
        val timestampIsMillis: Boolean,
        val hasIsShow: Boolean,
        val imgPathExpr: String,
    ) {
        val showCondition: String
            get() = if (hasIsShow) "COALESCE(${ident("isShow")}, 1) != 0" else "1=1"

        companion object {
            /** 不同微信版本的时间列名：旧版 EnMicroMsg.db 为 timestamp，8.0.80 实测为 createTime。 */
            private val TIMESTAMP_ALIASES = listOf("timestamp", "createTime", "create_time", "msgTime", "time")

            fun inspect(db: SQLiteDatabase): Schema {
                if (!tableExists(db, "message")) {
                    throw UnsupportedSchemaException("未找到 message 表，无法识别微信数据库")
                }
                val cols = columns(db, "message")
                val required = listOf("type", "isSend", "talker", "content")
                val missing = required.filter { actualName(cols, it) == null }
                val timestamp = TIMESTAMP_ALIASES.firstNotNullOfOrNull { actualName(cols, it) }
                if (missing.isNotEmpty() || timestamp == null) {
                    val missingLabels = missing + if (timestamp == null) listOf("timestamp/createTime") else emptyList()
                    throw UnsupportedSchemaException(
                        "message 表缺少必要字段：${missingLabels.joinToString()}（实际字段：${cols.values.joinToString()}）",
                    )
                }
                val msgId = actualName(cols, "msgId")?.let(::ident) ?: "rowid"
                val tsExpr = ident(timestamp)
                val maxTs = db.rawQuery("SELECT MAX($tsExpr) FROM message", null).use { cursor ->
                    if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else 0L
                }
                return Schema(
                    msgIdExpr = msgId,
                    timestampExpr = tsExpr,
                    timestampIsMillis = maxTs >= 100_000_000_000L,
                    hasIsShow = actualName(cols, "isShow") != null,
                    imgPathExpr = actualName(cols, "imgPath")?.let(::ident) ?: "NULL",
                )
            }

            fun tableExists(db: SQLiteDatabase, table: String): Boolean {
                db.rawQuery(
                    "SELECT 1 FROM sqlite_master WHERE type='table' AND name=? LIMIT 1",
                    arrayOf(table),
                ).use { cursor -> return cursor.moveToFirst() }
            }

            /** 返回 小写列名 -> 实际列名。 */
            fun columns(db: SQLiteDatabase, table: String): Map<String, String> {
                val result = HashMap<String, String>()
                db.rawQuery("PRAGMA table_info(${ident(table)})", null).use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    if (nameIndex >= 0) {
                        while (cursor.moveToNext()) {
                            val name = cursor.getString(nameIndex) ?: continue
                            result[name.lowercase()] = name
                        }
                    }
                }
                return result
            }

            fun actualName(columns: Map<String, String>, wanted: String): String? = columns[wanted.lowercase()]
        }
    }

    companion object {
        private const val SQLITE_HEADER = "SQLite format 3\u0000"

        /** 校验明文库、创建加速索引并返回统计信息。只作用于应用自己的明文副本。 */
        fun preparePlainDatabase(file: File): ArchiveStats {
            if (!file.isFile || file.length() == 0L) throw UnsupportedSchemaException("明文数据库文件不存在")
            val header = ByteArray(16)
            val read = FileInputStream(file).use { it.read(header) }
            if (read != 16 || String(header, Charsets.US_ASCII) != SQLITE_HEADER) {
                throw UnsupportedSchemaException("解密产物不是有效的 SQLite 明文数据库")
            }
            val db = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
            try {
                val integrity = db.rawQuery("PRAGMA quick_check", null).use { cursor ->
                    cursor.moveToFirst() && cursor.getString(0).equals("ok", ignoreCase = true)
                }
                if (!integrity) throw UnsupportedSchemaException("明文数据库完整性校验未通过")
                val schema = Schema.inspect(db)
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_wetrace_talker_ts ON message(talker, ${schema.timestampExpr})")
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_wetrace_timestamp ON message(${schema.timestampExpr})")
                val where = "${schema.showCondition} AND talker IS NOT NULL AND talker != ''"
                db.rawQuery(
                    "SELECT COUNT(*), COUNT(DISTINCT talker), MIN(${schema.timestampExpr}), MAX(${schema.timestampExpr}) FROM message WHERE $where",
                    null,
                ).use { cursor ->
                    if (!cursor.moveToFirst()) throw UnsupportedSchemaException("无法读取消息统计")
                    val count = cursor.getLong(0).toInt()
                    val conversations = cursor.getInt(1)
                    val first = if (cursor.isNull(2)) null else cursor.getLong(2)
                    val last = if (cursor.isNull(3)) null else cursor.getLong(3)
                    return ArchiveStats(
                        messageCount = count,
                        conversationCount = conversations,
                        firstMessageAt = first?.let(Formatters::toEpochMillis),
                        lastMessageAt = last?.let(Formatters::toEpochMillis),
                    )
                }
            } finally {
                db.close()
            }
        }

        fun parseChatroomDisplayNames(raw: String): Map<String, String> {
            val result = HashMap<String, String>()
            Regex("([A-Za-z0-9_\\-@.]{2,80})\\s*:\\s*\"([^\"]*)\"").findAll(raw).forEach { match ->
                result[match.groupValues[1]] = match.groupValues[2]
            }
            if (result.isEmpty()) {
                Regex("([A-Za-z0-9_\\-@.]{2,80}):([^;]+)").findAll(raw).forEach { match ->
                    result[match.groupValues[1]] = match.groupValues[2].trim().trim('"')
                }
            }
            return result
        }

        private fun ident(name: String): String = "\"" + name.replace("\"", "\"\"") + "\""

        private fun escapeLike(value: String): String = buildString(value.length + 8) {
            for (ch in value) {
                when (ch) {
                    '\\', '%', '_' -> {
                        append('\\')
                        append(ch)
                    }
                    else -> append(ch)
                }
            }
        }
    }
}
