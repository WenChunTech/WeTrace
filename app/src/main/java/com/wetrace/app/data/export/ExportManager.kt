package com.wetrace.app.data.export

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import android.os.Environment
import android.provider.MediaStore
import com.wetrace.app.data.db.ChatDatabase
import com.wetrace.app.data.media.EmojiRef
import com.wetrace.app.data.media.EmojiSegment
import com.wetrace.app.data.media.MediaRepository
import com.wetrace.app.data.model.ChatMessage
import com.wetrace.app.data.model.ExportConversation
import com.wetrace.app.data.model.ExportFileRef
import com.wetrace.app.data.model.ExportFormat
import com.wetrace.app.data.model.ExportQuery
import com.wetrace.app.data.model.ExportRecord
import com.wetrace.app.data.model.MessageCategory
import com.wetrace.app.data.model.MessageFilter
import com.wetrace.app.data.model.MessageKind
import com.wetrace.app.data.prefs.ArchivePreferences
import com.wetrace.app.data.remote.RemoteMediaUploader
import com.wetrace.app.data.repository.ArchiveRepository
import com.wetrace.app.util.Formatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.util.UUID

/** 负责执行导出、写入系统“下载/WeTrace”目录并记录导出历史。 */
class ExportManager(
    private val context: Context,
    private val repository: ArchiveRepository,
    private val preferences: ArchivePreferences,
    private val mediaRepository: MediaRepository? = null,
) {
    private val remoteCacheFile = File(context.filesDir, "media_uploads.tsv")
    private val pngExporter = PngExporter(mediaRepository)

    private fun exporters(remote: RemoteMediaUploader?): Map<ExportFormat, ChatExporter> = mapOf(
        ExportFormat.HTML to HtmlExporter(mediaRepository, remote),
        ExportFormat.SVG to SvgExporter(mediaRepository, File(context.cacheDir, "export_svg"), remote),
        ExportFormat.EXCEL to XlsxExporter(mediaRepository, remote),
        ExportFormat.CSV to CsvExporter(),
    )

    private class RemoteSession(
        val uploader: RemoteMediaUploader?,
        val note: String?,
    ) {
        fun summary(format: ExportFormat): String {
            val uploaderSummary = uploader?.summary(format).orEmpty()
            return listOfNotNull(note, uploaderSummary.takeIf { it.isNotBlank() }).joinToString("，")
        }
    }

    /**
     * 读取媒体服务器配置并探测可用性。未启用时返回空会话；配置了但服务器不可达时返回带说明的空会话，
     * 由调用方回退为内嵌媒体并在完成弹窗中提示。
     */
    private suspend fun resolveRemote(format: ExportFormat): RemoteSession {
        if (format != ExportFormat.HTML && format != ExportFormat.SVG && format != ExportFormat.EXCEL) {
            return RemoteSession(null, null)
        }
        val config = runCatching { preferences.mediaServerConfig.first() }.getOrNull()
        if (config == null || !config.isActive) return RemoteSession(null, null)
        val uploader = RemoteMediaUploader(config, remoteCacheFile)
        if (!uploader.ping()) {
            val note = if (format == ExportFormat.EXCEL) {
                "媒体服务器不可达，语音/视频未上传"
            } else {
                "媒体服务器不可达，已改为内嵌媒体"
            }
            return RemoteSession(null, note)
        }
        return RemoteSession(uploader, null)
    }

    suspend fun export(
        query: ExportQuery,
        format: ExportFormat,
        onProgress: (done: Int, total: Int) -> Unit,
        onStage: (label: String, done: Int, total: Int) -> Unit = { _, _, _ -> },
    ): ExportRecord = withContext(Dispatchers.IO) {
        val database = repository.databaseOrNull() ?: throw ExportException("本机归档尚未就绪")
        val now = System.currentTimeMillis()
        val filter = MessageFilter(
            keyword = query.keyword?.trim()?.takeIf { it.isNotEmpty() },
            category = query.category,
            dateRange = query.dateRange,
        )
        val conversations = database.resolveExportConversations(query, now)
        if (conversations.isEmpty()) throw ExportException("没有符合条件的消息，请调整范围或筛选条件后重试")
        val scopeLabel = buildScopeLabel(query, conversations)
        val stem = sanitizeFileStem(query.fileStem)
        if (format == ExportFormat.PNG) {
            return@withContext exportPng(database, conversations, filter, now, scopeLabel, stem, onProgress)
        }
        val total = conversations.sumOf { it.messageCount }
        val fileName = "${stem}_${Formatters.fileStamp(now)}.${format.extension}"
        val remoteSession = resolveRemote(format)
        if (format == ExportFormat.HTML || format == ExportFormat.SVG) {
            prefetchExportAvatars(database, conversations)
        }
        remoteSession.uploader?.let { uploader ->
            preuploadMedia(database, conversations, filter, now, format, uploader, onStage)
        }

        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, format.mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/WeTrace")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: throw ExportException("无法在“下载/WeTrace”中创建文件")
        var sizeBytes = 0L
        val result: ExportResult
        try {
            var lastReport = 0L
            val stream = resolver.openOutputStream(uri, "w") ?: throw ExportException("无法写入导出文件")
            stream.use { raw ->
                val counting = CountingOutputStream(raw)
                result = exporters(remoteSession.uploader).getValue(format).write(
                    database = database,
                    conversations = conversations,
                    filter = filter,
                    generatedAt = now,
                    output = counting,
                    onProgress = { done, totalCount ->
                        val timestamp = System.currentTimeMillis()
                        if (done >= totalCount || timestamp - lastReport >= 80) {
                            lastReport = timestamp
                            onProgress(done, totalCount)
                        }
                    },
                )
                counting.flush()
                sizeBytes = counting.bytesWritten
            }
            val doneValues = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(uri, doneValues, null, null)
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw wrapExportError(t)
        }
        val displayName = queryDisplayName(uri) ?: fileName
        val record = ExportRecord(
            id = UUID.randomUUID().toString(),
            fileName = displayName,
            format = format,
            uri = uri.toString(),
            createdAt = System.currentTimeMillis(),
            sizeBytes = sizeBytes,
            messageCount = result.messageCount,
            conversationCount = result.conversationCount,
            scopeLabel = scopeLabel,
            remoteSummary = remoteSession.summary(format),
        )
        runCatching { preferences.addExport(record) }
        record
    }

    /**
     * PNG 长图导出：内容过长时自动分页为多张 `_1.png`、`_2.png`…，每页分别写入“下载/WeTrace”。
     * 全部页面写入同一个导出记录（fileCount = 页数），任一步失败都会清理已创建的条目。
     */
    private suspend fun exportPng(
        database: ChatDatabase,
        conversations: List<ExportConversation>,
        filter: MessageFilter,
        now: Long,
        scopeLabel: String,
        stem: String,
        onProgress: (done: Int, total: Int) -> Unit,
    ): ExportRecord {
        prefetchExportAvatars(database, conversations)
        val stamp = Formatters.fileStamp(now)
        val resolver = context.contentResolver
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val created = ArrayList<Pair<Uri, String>>()
        var totalBytes = 0L
        val result: ExportResult
        try {
            var lastReport = 0L
            result = pngExporter.export(
                database = database,
                conversations = conversations,
                filter = filter,
                generatedAt = now,
                onProgress = { done, totalCount ->
                    val timestamp = System.currentTimeMillis()
                    if (done >= totalCount || timestamp - lastReport >= 80) {
                        lastReport = timestamp
                        onProgress(done, totalCount)
                    }
                },
                onStart = { totalPages ->
                    for (index in 1..totalPages) {
                        val name = if (totalPages == 1) {
                            "${stem}_$stamp.png"
                        } else {
                            "${stem}_${stamp}_$index.png"
                        }
                        val values = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, name)
                            put(MediaStore.Downloads.MIME_TYPE, ExportFormat.PNG.mimeType)
                            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/WeTrace")
                            put(MediaStore.Downloads.IS_PENDING, 1)
                        }
                        val uri = resolver.insert(collection, values)
                            ?: throw ExportException("无法在“下载/WeTrace”中创建文件")
                        created += uri to name
                    }
                },
                onPage = { index, _, bytes ->
                    val uri = created.getOrNull(index)?.first ?: throw ExportException("无法写入导出文件")
                    val stream = resolver.openOutputStream(uri, "w") ?: throw ExportException("无法写入导出文件")
                    stream.use { it.write(bytes) }
                    totalBytes += bytes.size
                    val doneValues = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                    resolver.update(uri, doneValues, null, null)
                },
            )
        } catch (t: Throwable) {
            created.forEach { (uri, _) -> runCatching { resolver.delete(uri, null, null) } }
            throw wrapExportError(t)
        }
        if (created.isEmpty()) throw ExportException("导出失败，请重试")
        val names = created.map { (uri, fallback) -> queryDisplayName(uri) ?: fallback }
        val record = ExportRecord(
            id = UUID.randomUUID().toString(),
            fileName = names.first(),
            format = ExportFormat.PNG,
            uri = created.first().first.toString(),
            createdAt = System.currentTimeMillis(),
            sizeBytes = totalBytes,
            messageCount = result.messageCount,
            conversationCount = result.conversationCount,
            scopeLabel = scopeLabel,
            pageCount = created.size,
            extraFiles = created.drop(1).mapIndexed { index, (uri, _) ->
                ExportFileRef(fileName = names[index + 1], uri = uri.toString())
            },
        )
        runCatching { preferences.addExport(record) }
        return record
    }

    private fun wrapExportError(t: Throwable): Throwable = when (t) {
        is ExportException -> t
        is kotlinx.coroutines.CancellationException -> t
        else -> ExportException(t.message?.takeIf { it.isNotBlank() } ?: "导出失败（${t.javaClass.simpleName}）")
    }

    /** 批量预取会话头像（HTML / SVG / PNG 导出前），避免逐个头像启动 root 进程。 */
    private suspend fun prefetchExportAvatars(database: ChatDatabase, conversations: List<ExportConversation>) {
        val repo = mediaRepository ?: return
        val names = buildList {
            conversations.forEach { add(it.talker) }
            database.selfUsername()?.let(::add)
        }.distinct()
        if (names.isEmpty()) return
        runCatching {
            names.chunked(80).forEach { chunk -> repo.prefetchAvatars(chunk) }
        }
    }

    /**
     * 正式写入文件前，把本次导出会引用的二进制非文本媒体预先上传到媒体服务器：
     * - HTML / SVG：头像、内置表情 PNG、图片缩略图、视频封面与视频原文件、表情包、应用缩略图、
     *   语音（SILK 先解码为 WAV）、文件消息附件；
     * - Excel：图片缩略图、视频封面与视频原文件、表情包、应用缩略图、语音（WAV）。
     * 上传进度通过 [onStage] 汇报；单个资源失败由上传器熔断并在导出时回退，不会中断导出。
     */
    private suspend fun preuploadMedia(
        database: ChatDatabase,
        conversations: List<ExportConversation>,
        filter: MessageFilter,
        generatedAt: Long,
        format: ExportFormat,
        uploader: RemoteMediaUploader,
        onStage: (label: String, done: Int, total: Int) -> Unit,
    ) {
        val isExcel = format == ExportFormat.EXCEL
        val needsAvatars = !isExcel
        val mediaStore = ExportMediaStore(mediaRepository, uploader)
        val avatars = if (needsAvatars) AvatarStore(mediaRepository, database, uploader) else null
        val catalog = if (needsAvatars) mediaStore.catalog() else null

        val avatarNames = LinkedHashSet<String>()
        val imageHashes = LinkedHashSet<String>()
        val videoNames = LinkedHashSet<String>()
        val stickerMd5s = LinkedHashSet<String>()
        val stickerRemoteUrls = HashMap<String, List<String>>()
        val emojiRefs = LinkedHashMap<String, EmojiRef>()
        val voiceNames = LinkedHashSet<String>()
        val fileTitles = LinkedHashSet<String>()

        if (needsAvatars) {
            conversations.forEach { avatarNames += it.talker }
            avatars?.selfUsername()?.takeIf { it.isNotBlank() }?.let { avatarNames += it }
        }
        for (conversation in conversations) {
            currentCoroutineContext().ensureActive()
            val isGroup = conversation.isGroup
            database.forEachMessageAwait(conversation.talker, filter, generatedAt) { message ->
                if (needsAvatars && message.kind != MessageKind.SYSTEM) {
                    val username = avatars?.usernameFor(message.talker, isGroup, message.isSend, message.senderId)
                    if (!username.isNullOrBlank()) avatarNames += username
                }
                when (message.kind) {
                    MessageKind.IMAGE -> message.image?.hash?.trim()?.takeIf { it.isNotEmpty() }?.let { imageHashes += it }
                    MessageKind.VIDEO -> message.video?.fileName?.trim()?.takeIf { it.isNotEmpty() }?.let { videoNames += it }
                    MessageKind.STICKER -> message.sticker?.md5?.trim()?.takeIf { it.isNotEmpty() }?.let { md5 ->
                        stickerMd5s += md5
                        message.sticker.remoteUrls.takeIf { it.isNotEmpty() }?.let { stickerRemoteUrls[md5] = it }
                    }
                    MessageKind.APP, MessageKind.FILE, MessageKind.LINK -> {
                        message.app?.thumbHash?.trim()?.takeIf { it.isNotEmpty() }?.let { imageHashes += it }
                        if (!isExcel && message.app?.isFile == true) {
                            message.app.title.trim().takeIf { it.isNotEmpty() }?.let { fileTitles += it }
                        }
                    }
                    MessageKind.VOICE -> message.voice?.fileName?.trim()?.takeIf { it.isNotEmpty() }?.let { voiceNames += it }
                    MessageKind.TEXT -> if (catalog != null) {
                        val clean = ExportSupport.cleanXmlText(message.text.replace("\u0000", ""))
                        for (segment in catalog.split(clean)) {
                            if (segment is EmojiSegment.Emoji && !emojiRefs.containsKey(segment.ref.key)) {
                                emojiRefs[segment.ref.key] = segment.ref
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }

        val total = avatarNames.size + imageHashes.size + videoNames.size + stickerMd5s.size +
            emojiRefs.size + voiceNames.size + fileTitles.size
        if (total == 0) {
            onStage("", 0, 0)
            return
        }
        var done = 0
        onStage(UPLOAD_STAGE_LABEL, 0, total)
        uploader.transferListener = { name, uploaded, totalBytes ->
            if (totalBytes > 0) {
                val percent = ((uploaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                onStage("正在上传 $name · $percent%", done, total)
            }
        }
        suspend fun tick() {
            done++
            onStage(UPLOAD_STAGE_LABEL, done, total)
        }
        try {
            for (name in avatarNames) {
                currentCoroutineContext().ensureActive()
                avatars?.uri(name)
                tick()
            }
            for (hash in imageHashes) {
                currentCoroutineContext().ensureActive()
                mediaStore.imageUri(hash)
                tick()
            }
            for (fileName in videoNames) {
                currentCoroutineContext().ensureActive()
                mediaStore.uploadVideoFile(fileName)
                mediaStore.videoUri(fileName)
                tick()
            }
            for (md5 in stickerMd5s) {
                currentCoroutineContext().ensureActive()
                mediaStore.stickerUri(md5, stickerRemoteUrls[md5].orEmpty())
                tick()
            }
            for (ref in emojiRefs.values) {
                currentCoroutineContext().ensureActive()
                mediaStore.emojiUri(ref)
                tick()
            }
            for (fileName in voiceNames) {
                currentCoroutineContext().ensureActive()
                mediaStore.uploadVoice(fileName)
                tick()
            }
            for (title in fileTitles) {
                currentCoroutineContext().ensureActive()
                mediaStore.uploadFileAttachment(title)
                tick()
            }
        } finally {
            uploader.transferListener = null
        }
        onStage("", 0, 0)
    }

    /** Excel / 表格预览中“媒体预览”列的说明文案（正式导出时该列会内嵌缩略图或添加播放链接）。 */
    private fun excelMediaPreview(message: ChatMessage): String = when (message.kind) {
        MessageKind.IMAGE -> {
            val w = message.image?.width ?: 0
            val h = message.image?.height ?: 0
            if (w > 0 && h > 0) "图片 ${w}×${h}" else "图片缩略图"
        }
        MessageKind.VIDEO -> {
            val seconds = message.video?.durationSeconds ?: 0
            if (seconds > 0) "视频封面 · ${seconds}″" else "视频封面"
        }
        MessageKind.STICKER -> "表情图片"
        MessageKind.APP, MessageKind.FILE, MessageKind.LINK ->
            if (!message.app?.thumbHash.isNullOrBlank()) "应用缩略图" else ""
        MessageKind.VOICE -> {
            val seconds = message.voice?.durationSeconds ?: 0
            if (seconds > 0) "语音 ${seconds}″ · 链接" else "语音 · 链接"
        }
        else -> ""
    }

    suspend fun removeHistory(id: String) {
        preferences.removeExport(id)
    }

    /**
     * 批量清除导出记录；`deleteFiles = true` 时同时删除 `下载/WeTrace` 中对应的导出文件（MediaStore 条目）。
     * 返回给用户的结果提示，例如「已清除 2 条导出记录，删除 3 个文件」。
     */
    suspend fun removeHistory(records: List<ExportRecord>, deleteFiles: Boolean = false): String = withContext(Dispatchers.IO) {
        if (records.isEmpty()) return@withContext ""
        var deleted = 0
        var failed = 0
        if (deleteFiles) {
            val resolver = context.contentResolver
            records.flatMap { it.allFiles }.forEach { file ->
                val uri = runCatching { file.uri.toUri() }.getOrNull()
                if (uri != null && uri.scheme == "content") {
                    val ok = runCatching { resolver.delete(uri, null, null) > 0 }.getOrDefault(false)
                    if (ok) deleted++ else failed++
                }
            }
        }
        preferences.removeExports(records.map { it.id })
        buildString {
            append("已清除 ${records.size} 条导出记录")
            if (deleteFiles) {
                append("，删除 $deleted 个文件")
                if (failed > 0) append("，$failed 个文件未能删除")
            }
        }
    }

    /**
     * 生成导出预览：HTML 使用与正式导出相同的生成器渲染到缓存文件；
     * Excel / CSV 按正式导出的列与行顺序截取前若干行；
     * PNG 渲染第 1 页长图（含头像）到缓存文件；SVG 与 HTML 一样渲染到缓存文件并用 WebView 预览。
     * 预览会截断展示内容，但统计数字始终对应完整导出范围。
     */
    suspend fun preview(query: ExportQuery, format: ExportFormat): ExportPreview = withContext(Dispatchers.IO) {
        val database = repository.databaseOrNull() ?: throw ExportException("本机归档尚未就绪")
        val now = System.currentTimeMillis()
        val filter = MessageFilter(
            keyword = query.keyword?.trim()?.takeIf { it.isNotEmpty() },
            category = query.category,
            dateRange = query.dateRange,
        )
        val conversations = database.resolveExportConversations(query, now)
        if (conversations.isEmpty()) throw ExportException("没有符合条件的消息，请调整范围或筛选条件后重试")
        val totalMessages = conversations.sumOf { it.messageCount }
        val scopeLabel = buildScopeLabel(query, conversations)
        when (format) {
            ExportFormat.HTML, ExportFormat.SVG -> {
                prefetchExportAvatars(database, conversations)
                val dir = File(context.cacheDir, "export_preview").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val isSvg = format == ExportFormat.SVG
                val file = File(dir, if (isSvg) "preview.svg" else "preview.html")
                val previewConversations = conversations.take(HTML_PREVIEW_MAX_CONVERSATIONS).map { conversation ->
                    conversation.copy(
                        messageCount = minOf(conversation.messageCount, HTML_PREVIEW_MESSAGES_PER_CONVERSATION),
                    )
                }
                val previewFilter = filter.copy(limit = HTML_PREVIEW_MESSAGES_PER_CONVERSATION)
                // 预览只在本地渲染，不上传任何媒体；媒体服务器仅用于正式导出。
                try {
                    file.outputStream().buffered(64 * 1024).use { output ->
                        exporters(null).getValue(format).write(
                            database = database,
                            conversations = previewConversations,
                            filter = previewFilter,
                            generatedAt = now,
                            output = output,
                            onProgress = { _, _ -> },
                        )
                    }
                } catch (t: Throwable) {
                    file.delete()
                    throw wrapPreviewError(t)
                }
                val shown = previewConversations.sumOf { it.messageCount }
                ExportPreview(
                    format = format,
                    scopeLabel = scopeLabel,
                    totalMessages = totalMessages,
                    totalConversations = conversations.size,
                    shownMessages = shown,
                    shownConversations = previewConversations.size,
                    truncated = previewConversations.size < conversations.size || shown < totalMessages,
                    htmlPath = if (isSvg) null else file.absolutePath,
                    svgPath = if (isSvg) file.absolutePath else null,
                )
            }
            ExportFormat.PNG -> {
                prefetchExportAvatars(database, conversations)
                val dir = File(context.cacheDir, "export_preview").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val file = File(dir, "preview.png")
                try {
                    val result = pngExporter.preview(
                        database = database,
                        conversations = conversations,
                        filter = filter,
                        generatedAt = now,
                        totalMessages = totalMessages,
                    )
                    file.writeBytes(result.png)
                    ExportPreview(
                        format = format,
                        scopeLabel = scopeLabel,
                        totalMessages = totalMessages,
                        totalConversations = conversations.size,
                        shownMessages = result.shownMessages,
                        shownConversations = result.shownConversations,
                        truncated = result.shownMessages < totalMessages ||
                            result.shownConversations < conversations.size,
                        imagePath = file.absolutePath,
                    )
                } catch (t: Throwable) {
                    file.delete()
                    throw wrapPreviewError(t)
                }
            }
            ExportFormat.EXCEL, ExportFormat.CSV -> {
                val isExcel = format == ExportFormat.EXCEL
                val messageRows = ArrayList<List<String>>()
                var shownConversations = 0
                for (conversation in conversations) {
                    val remaining = TABLE_PREVIEW_MAX_ROWS - messageRows.size
                    if (remaining <= 0) break
                    val before = messageRows.size
                    database.forEachMessage(conversation.talker, filter.copy(limit = remaining), now) { message ->
                        messageRows += if (isExcel) {
                            listOf(
                                conversation.displayName,
                                Formatters.formatExportDateTime(message.timestamp),
                                message.senderName,
                                ExportSupport.directionLabel(message),
                                message.kind.label,
                                message.text,
                                excelMediaPreview(message),
                            )
                        } else {
                            listOf(
                                conversation.displayName,
                                Formatters.formatExportDateTime(message.timestamp),
                                message.senderName,
                                ExportSupport.directionLabel(message),
                                message.kind.label,
                                message.text,
                            )
                        }
                    }
                    if (messageRows.size > before) shownConversations++
                }
                val sheets = ArrayList<ExportPreviewSheet>(2)
                sheets += ExportPreviewSheet(
                    title = "聊天记录",
                    columns = if (isExcel) {
                        listOf("会话", "发送时间", "发送者", "方向", "消息类型", "内容", "媒体预览")
                    } else {
                        listOf("会话", "发送时间", "发送者", "方向", "消息类型", "内容")
                    },
                    rows = messageRows,
                )
                if (format == ExportFormat.EXCEL) {
                    val overviewRows = conversations.take(OVERVIEW_PREVIEW_MAX_ROWS).map { conversation ->
                        listOf(
                            conversation.displayName,
                            if (conversation.isGroup) "群聊" else "单聊",
                            conversation.messageCount.toString(),
                            Formatters.formatExportDateTime(conversation.lastTimestamp),
                            conversation.lastPreview,
                        )
                    }
                    sheets += ExportPreviewSheet(
                        title = "会话概览",
                        columns = listOf("会话名称", "类型", "消息数", "最后消息时间", "最后消息"),
                        rows = overviewRows,
                    )
                }
                ExportPreview(
                    format = format,
                    scopeLabel = scopeLabel,
                    totalMessages = totalMessages,
                    totalConversations = conversations.size,
                    shownMessages = messageRows.size,
                    shownConversations = shownConversations,
                    truncated = messageRows.size < totalMessages,
                    sheets = sheets,
                )
            }
        }
    }

    private fun wrapPreviewError(t: Throwable): Throwable = when (t) {
        is ExportException -> t
        is kotlinx.coroutines.CancellationException -> t
        else -> ExportException(t.message?.takeIf { it.isNotBlank() } ?: "生成预览失败")
    }

    private fun buildScopeLabel(query: ExportQuery, conversations: List<ExportConversation>): String {
        val base = when {
            !query.keyword.isNullOrBlank() -> "搜索“${query.keyword.trim().take(20)}”"
            query.talkers != null && conversations.size == 1 -> "会话：${conversations.first().displayName}"
            query.talkers != null -> "${conversations.size} 个会话"
            else -> "全部会话"
        }
        val qualifiers = buildList {
            if (query.category != MessageCategory.ALL) add(query.category.label)
            if (!query.dateRange.isAll) add(query.dateRange.label)
        }
        return if (qualifiers.isEmpty()) base else "$base · ${qualifiers.joinToString(" · ")}"
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    private fun sanitizeFileStem(raw: String): String {
        val cleaned = raw.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim()
        return cleaned.ifBlank { "聊天记录" }.take(28)
    }

    private class CountingOutputStream(delegate: OutputStream) : FilterOutputStream(delegate) {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            bytesWritten++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            bytesWritten += len
        }
    }

    companion object {
        const val HTML_PREVIEW_MAX_CONVERSATIONS = 6
        const val HTML_PREVIEW_MESSAGES_PER_CONVERSATION = 30
        const val TABLE_PREVIEW_MAX_ROWS = 150
        const val OVERVIEW_PREVIEW_MAX_ROWS = 200
        const val UPLOAD_STAGE_LABEL = "正在上传媒体到服务器"
    }
}
