package com.wetrace.app.data.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.ImageSpan
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.core.graphics.withClip
import androidx.core.graphics.withTranslation
import com.wetrace.app.data.db.ChatDatabase
import com.wetrace.app.data.media.EmojiCatalog
import com.wetrace.app.data.media.EmojiRef
import com.wetrace.app.data.media.EmojiSegment
import com.wetrace.app.data.media.MediaRepository
import com.wetrace.app.data.model.AppContent
import com.wetrace.app.data.model.ChatMessage
import com.wetrace.app.data.model.ExportConversation
import com.wetrace.app.data.model.MessageFilter
import com.wetrace.app.data.model.MessageKind
import com.wetrace.app.util.AvatarPalette
import com.wetrace.app.util.Formatters
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** PNG 长图预览结果：只包含第 1 页，以及预览实际展示的消息/会话数。 */
data class PngPreviewResult(
    val png: ByteArray,
    val shownMessages: Int,
    val shownConversations: Int,
)

/**
 * 把聊天记录渲染为 PNG 长图（类似微信“导出聊天记录为图片”）：
 * - 文本气泡（内置表情、超长文本自动分块续页，不截断）；
 * - 图片消息（缩略图）、视频（封面 + 播放按钮 + 时长）、表情包（首帧/原图）、语音气泡（时长）；
 * - 文件、链接、小程序、引用等应用消息渲染为卡片（标题、描述、引用块、来源、缩略图）；
 * - 单页内容高度超过上限时自动分页为多张长图，页数不设上限。
 */
class PngExporter(private val mediaRepository: MediaRepository? = null) {

    /**
     * 正式导出：先完成排版，再逐页渲染并通过 [onPage] 回调 PNG 字节，每页渲染完成后立即回收位图。
     * 内容量不设上限（页数不限），整段聊天记录会完整分页输出。
     */
    suspend fun export(
        database: ChatDatabase,
        conversations: List<ExportConversation>,
        filter: MessageFilter,
        generatedAt: Long,
        onProgress: (done: Int, total: Int) -> Unit,
        onStart: suspend (totalPages: Int) -> Unit,
        onPage: suspend (index: Int, totalPages: Int, png: ByteArray) -> Unit,
    ): ExportResult {
        val avatars = AvatarStore(mediaRepository, database)
        val emojiStore = createEmojiStore()
        val mediaStore = PngMediaStore(mediaRepository)
        try {
            val total = conversations.sumOf { it.messageCount }
            val layoutTotal = total.coerceAtLeast(1)
            val layoutCap = total / 10
            val collected = collectBlocks(
                database = database,
                conversations = conversations,
                filter = filter,
                generatedAt = generatedAt,
                avatars = avatars,
                emojiStore = emojiStore,
                mediaStore = mediaStore,
                totalHeightLimit = null,
                progressTotal = layoutTotal,
                // 排版阶段只占用进度条前 10%，避免在逐页渲染前就显示 100%。
                onProgress = { done, _ ->
                    val scaled = if (layoutCap > 0) (done.toLong() * layoutCap / layoutTotal).toInt() else 0
                    onProgress(scaled, total)
                },
            )
            if (collected.messageCount == 0) {
                throw ExportException("没有符合条件的消息，请调整范围或筛选条件后重试")
            }
            val pages = paginate(collected.blocks, PAGE_CONTENT_MAX_HEIGHT)
            collected.blocks = emptyList()
            onStart(pages.size)
            var renderedMessages = 0
            pages.forEachIndexed { index, page ->
                currentCoroutineContext().ensureActive()
                val pageMessages = page.count { (it is Block.Message && !it.continuation) || it is Block.System }
                val bitmap = RenderSession(emojiStore, mediaStore).drawPage(
                    page = page,
                    pageIndex = index,
                    totalPages = pages.size,
                    generatedAt = generatedAt,
                    conversationCount = collected.conversationCount,
                    totalMessages = collected.messageCount,
                    showPageNumber = true,
                )
                try {
                    val bytes = bitmap.toPngBytes()
                    onPage(index, pages.size, bytes)
                } finally {
                    bitmap.recycle()
                }
                // 渲染完成后立即释放该页的排版块，避免超长记录导出时内存持续累积。
                page.clear()
                renderedMessages += pageMessages
                onProgress(renderedMessages, collected.messageCount)
            }
            return ExportResult(
                messageCount = collected.messageCount,
                conversationCount = collected.conversationCount,
            )
        } finally {
            mediaStore.recycle()
            emojiStore.recycle()
            avatars.recycle()
        }
    }

    /** 导出预览：只渲染第 1 页的前若干条消息，高度限制在 [PREVIEW_MAX_HEIGHT] 内。 */
    suspend fun preview(
        database: ChatDatabase,
        conversations: List<ExportConversation>,
        filter: MessageFilter,
        generatedAt: Long,
        totalMessages: Int,
    ): PngPreviewResult {
        val avatars = AvatarStore(mediaRepository, database)
        val emojiStore = createEmojiStore()
        val mediaStore = PngMediaStore(mediaRepository)
        try {
            val previewConversations = conversations.take(PREVIEW_MAX_CONVERSATIONS).map { conversation ->
                conversation.copy(
                    messageCount = min(conversation.messageCount, PREVIEW_MESSAGES_PER_CONVERSATION),
                )
            }
            val previewFilter = filter.copy(limit = PREVIEW_MESSAGES_PER_CONVERSATION)
            val collected = collectBlocks(
                database = database,
                conversations = previewConversations,
                filter = previewFilter,
                generatedAt = generatedAt,
                avatars = avatars,
                emojiStore = emojiStore,
                mediaStore = mediaStore,
                totalHeightLimit = PREVIEW_MAX_HEIGHT,
                progressTotal = totalMessages,
                onProgress = { _, _ -> },
            )
            val pages = paginate(collected.blocks, PREVIEW_MAX_HEIGHT)
            val firstPage = pages.firstOrNull().orEmpty()
            val bitmap = RenderSession(emojiStore, mediaStore).drawPage(
                page = firstPage,
                pageIndex = 0,
                totalPages = 1,
                generatedAt = generatedAt,
                conversationCount = collected.conversationCount,
                totalMessages = collected.messageCount,
                showPageNumber = false,
            )
            val bytes = try {
                bitmap.toPngBytes()
            } finally {
                bitmap.recycle()
            }
            return PngPreviewResult(
                png = bytes,
                shownMessages = collected.messageCount,
                shownConversations = collected.conversationCount,
            )
        } finally {
            mediaStore.recycle()
            emojiStore.recycle()
            avatars.recycle()
        }
    }

    private suspend fun createEmojiStore(): PngEmojiStore {
        val catalog = runCatching { mediaRepository?.emojiCatalog() }.getOrNull()
        return PngEmojiStore(mediaRepository, catalog, EMOJI_SIZE_PX)
    }

    private class CollectResult(
        var blocks: List<Block>,
        val messageCount: Int,
        val conversationCount: Int,
    )

    private suspend fun collectBlocks(
        database: ChatDatabase,
        conversations: List<ExportConversation>,
        filter: MessageFilter,
        generatedAt: Long,
        avatars: AvatarStore,
        emojiStore: PngEmojiStore,
        mediaStore: PngMediaStore,
        totalHeightLimit: Int?,
        progressTotal: Int,
        onProgress: (done: Int, total: Int) -> Unit,
    ): CollectResult {
        val session = RenderSession(emojiStore, mediaStore)
        val blocks = ArrayList<Block>()
        var height = 0
        var messages = 0
        var convCount = 0
        outer@ for (conversation in conversations) {
            currentCoroutineContext().ensureActive()
            val header = session.buildConversationHeader(conversation, avatars)
            if (totalHeightLimit != null && height + header.height > totalHeightLimit) break@outer
            blocks += header
            height += header.height
            convCount++
            var lastDay: LocalDate? = null
            var hitLimit = false
            database.forEachMessageAwait(conversation.talker, filter, generatedAt) { message ->
                if (hitLimit) return@forEachMessageAwait
                val day = Formatters.dayKey(message.timestamp)
                if (day != lastDay) {
                    val dayBlock = Block.Day(label = Formatters.formatDayFull(message.timestamp), height = DAY_HEIGHT)
                    if (totalHeightLimit != null && height + dayBlock.height > totalHeightLimit) {
                        hitLimit = true
                        return@forEachMessageAwait
                    }
                    blocks += dayBlock
                    height += dayBlock.height
                    lastDay = day
                }
                val built = session.buildMessageBlocks(message, conversation.isGroup, avatars)
                for (block in built) {
                    if (totalHeightLimit != null && height + block.height > totalHeightLimit) {
                        hitLimit = true
                        return@forEachMessageAwait
                    }
                    blocks += block
                    height += block.height
                }
                messages++
                if (messages % 20 == 0) onProgress(messages, progressTotal)
            }
            if (hitLimit) break@outer
            onProgress(messages, progressTotal)
        }
        return CollectResult(blocks, messages, convCount)
    }

    /** 按内容高度分页，避免会话标题或日期分隔孤零零留在页尾。 */
    private fun paginate(blocks: List<Block>, contentLimit: Int): MutableList<MutableList<Block>> {
        val pages = ArrayList<MutableList<Block>>()
        var current = ArrayList<Block>()
        var used = 0
        fun flush() {
            if (current.isNotEmpty()) {
                pages += current
                current = ArrayList()
                used = 0
            }
        }
        for (block in blocks) {
            val reserve = when (block) {
                is Block.ConversationHeader -> 220
                is Block.Day -> 150
                is Block.Message -> 0
                is Block.System -> 40
            }
            if (current.isNotEmpty() && used + block.height + reserve > contentLimit) flush()
            current += block
            used += block.height
        }
        flush()
        return pages
    }

    private sealed interface Block {
        val height: Int

        data class ConversationHeader(
            val conversation: ExportConversation,
            val avatar: Bitmap?,
            override val height: Int,
        ) : Block

        data class Day(val label: String, override val height: Int) : Block

        data class System(
            val layout: StaticLayout,
            val pillWidth: Int,
            val pillHeight: Int,
            override val height: Int,
        ) : Block

        data class Message(
            val message: ChatMessage,
            val avatar: Bitmap?,
            val avatarSeed: String,
            val avatarInitial: String,
            val metaText: String,
            val content: Content,
            val continuation: Boolean = false,
            override val height: Int,
        ) : Block
    }

    /** 消息气泡里的具体内容（文本 / 图片 / 视频 / 表情 / 语音 / 卡片）。 */
    private sealed interface Content {
        val width: Int
        val height: Int

        data class Text(
            val layout: StaticLayout,
            override val width: Int,
            override val height: Int,
        ) : Content

        data class Image(
            val key: String,
            override val width: Int,
            override val height: Int,
        ) : Content

        data class Video(
            val key: String,
            val duration: String?,
            override val width: Int,
            override val height: Int,
        ) : Content

        data class Sticker(
            val key: String,
            override val width: Int,
            override val height: Int,
        ) : Content

        data class Voice(
            override val width: Int,
            override val height: Int,
            val label: String,
        ) : Content

        data class Card(
            override val width: Int,
            override val height: Int,
            val title: StaticLayout?,
            val body: StaticLayout?,
            val quote: StaticLayout?,
            val quoteHeight: Int,
            val footer: String,
            val thumbKey: String?,
            val leadingIcon: String?,
        ) : Content
    }

    /** 一次渲染使用的画笔与布局逻辑（非线程安全，每次导出/预览单独创建）。 */
    private inner class RenderSession(
        private val emojiStore: PngEmojiStore? = null,
        private val mediaStore: PngMediaStore? = null,
    ) {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        private val boldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        private val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            textSize = META_SIZE
        }
        private val bubbleTextOther = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            textSize = TEXT_SIZE
            color = TEXT_COLOR
        }
        private val bubbleTextMe = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            textSize = TEXT_SIZE
            color = Color.WHITE
        }
        private val systemTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            textSize = 20f
            color = MUTED_COLOR
        }
        private val cardTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textSize = 24f
            color = TEXT_COLOR
        }
        private val cardBodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            textSize = 20f
            color = CARD_BODY_COLOR
        }
        private val cardQuotePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            textSize = 19f
            color = CARD_QUOTE_COLOR
        }
        private val cardFooterPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            textSize = 17f
            color = MUTED_COLOR
        }
        private val avatarBitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val initialPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }

        suspend fun buildConversationHeader(conversation: ExportConversation, avatars: AvatarStore): Block.ConversationHeader {
            val avatar = avatars.bitmap(conversation.talker, maxSize = 128)
            return Block.ConversationHeader(conversation, avatar, height = CONV_HEADER_HEIGHT)
        }

        /** 构建一条消息对应的一个或多个块（超长文本会拆成多块续排；系统消息单独成块）。 */
        suspend fun buildMessageBlocks(message: ChatMessage, isGroup: Boolean, avatars: AvatarStore): List<Block> {
            if (message.kind == MessageKind.SYSTEM) return listOf(buildSystemBlock(message))
            val own = message.isSend
            val username = avatars.usernameFor(message.talker, isGroup, own, message.senderId)
            val avatar = avatars.bitmap(username, maxSize = 128)
            val seed = username ?: message.talker
            val initial = AvatarPalette.initial(if (own) "我" else message.senderName, false)
            val clock = Formatters.formatClock(message.timestamp)
            val metaText = if (isGroup && !own) "${message.senderName} · $clock" else clock

            val content: Content? = when (message.kind) {
                MessageKind.IMAGE -> buildImageContent(message)
                MessageKind.VIDEO -> buildVideoContent(message)
                MessageKind.STICKER -> buildStickerContent(message)
                MessageKind.VOICE -> buildVoiceContent(message)
                MessageKind.FILE -> message.app?.let { buildFileContent(it) }
                MessageKind.LINK, MessageKind.APP -> message.app?.let { buildAppContent(it) }
                else -> null
            }
            if (content != null) {
                val height = max(AVATAR_SIZE, META_HEIGHT + content.height) + MESSAGE_GAP
                return listOf(
                    Block.Message(
                        message = message,
                        avatar = avatar,
                        avatarSeed = seed,
                        avatarInitial = initial,
                        metaText = metaText,
                        content = content,
                        height = height,
                    ),
                )
            }
            return buildTextBlocks(message, own, avatar, seed, initial, metaText)
        }

        private fun buildSystemBlock(message: ChatMessage): Block.System {
            val label = message.text.replace("\u0000", "").replace(Regex("\\s+"), " ").trim().ifBlank { "系统消息" }
            val maxWidth = CONTENT_WIDTH - 80
            val layout = buildLayout(
                text = label,
                paint = systemTextPaint,
                width = maxWidth,
                alignment = Layout.Alignment.ALIGN_CENTER,
                maxLines = 4,
                ellipsize = TextUtils.TruncateAt.END,
            )
            var maxLine = 0f
            for (line in 0 until layout.lineCount) maxLine = max(maxLine, layout.getLineWidth(line))
            val pillWidth = (ceil(maxLine).toInt() + 36).coerceIn(84, maxWidth + 36)
            val pillHeight = layout.height + 16
            return Block.System(layout = layout, pillWidth = pillWidth, pillHeight = pillHeight, height = pillHeight + 16)
        }

        /** 文本气泡：超过 [MAX_CHUNK_CHARS] 的长文本拆成多个续排块，避免截断或单页位图过高。 */
        private suspend fun buildTextBlocks(
            message: ChatMessage,
            own: Boolean,
            avatar: Bitmap?,
            seed: String,
            initial: String,
            metaText: String,
        ): List<Block> {
            val paint = if (own) bubbleTextMe else bubbleTextOther
            val raw = message.text.replace("\u0000", "").ifBlank { " " }
            val chunks = splitTextChunks(raw, MAX_CHUNK_CHARS)
            val blocks = ArrayList<Block>(chunks.size)
            chunks.forEachIndexed { index, chunk ->
                val spanned = buildEmojiText(chunk)
                val layout = buildLayout(spanned, paint, TEXT_MAX_WIDTH)
                var maxLine = 0f
                for (line in 0 until layout.lineCount) {
                    maxLine = max(maxLine, layout.getLineWidth(line))
                }
                val bubbleWidth = (ceil(maxLine).toInt().coerceAtMost(TEXT_MAX_WIDTH) + BUBBLE_PAD_X * 2)
                    .coerceAtLeast(MIN_BUBBLE_WIDTH)
                val bubbleHeight = layout.height + BUBBLE_PAD_Y * 2
                val continuation = index > 0
                val height = if (continuation) {
                    bubbleHeight + CONTINUATION_GAP
                } else {
                    max(AVATAR_SIZE, META_HEIGHT + bubbleHeight) + MESSAGE_GAP
                }
                blocks += Block.Message(
                    message = message,
                    avatar = if (continuation) null else avatar,
                    avatarSeed = seed,
                    avatarInitial = initial,
                    metaText = if (continuation) "" else metaText,
                    content = Content.Text(layout = layout, width = bubbleWidth, height = bubbleHeight),
                    continuation = continuation,
                    height = height,
                )
            }
            return blocks
        }

        private suspend fun buildImageContent(message: ChatMessage): Content? {
            val hash = message.image?.hash?.trim().orEmpty()
            if (hash.isEmpty()) return null
            val key = "img:$hash"
            val bitmap = mediaStore?.bitmap(key) ?: return null
            val iw = message.image?.width ?: 0
            val ih = message.image?.height ?: 0
            val ratio = when {
                iw > 0 && ih > 0 -> ih.toFloat() / iw
                bitmap.width > 0 -> bitmap.height.toFloat() / bitmap.width
                else -> 0.75f
            }
            val width = MEDIA_WIDTH
            val height = (width * ratio).roundToInt().coerceIn(110, 420)
            return Content.Image(key = key, width = width, height = height)
        }

        private suspend fun buildVideoContent(message: ChatMessage): Content? {
            val fileName = message.video?.fileName?.trim().orEmpty()
            if (fileName.isEmpty()) return null
            val key = "vid:$fileName"
            mediaStore?.bitmap(key) ?: return null
            val seconds = message.video?.durationSeconds ?: 0
            val duration = if (seconds > 0) {
                "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
            } else {
                null
            }
            return Content.Video(key = key, duration = duration, width = MEDIA_WIDTH, height = MEDIA_VIDEO_HEIGHT)
        }

        private suspend fun buildStickerContent(message: ChatMessage): Content? {
            val md5 = message.sticker?.md5?.trim().orEmpty()
            if (md5.isEmpty()) return null
            mediaStore?.registerSticker(md5, message.sticker?.remoteUrls.orEmpty())
            val key = "stk:$md5"
            val bitmap = mediaStore?.bitmap(key) ?: return null
            val sw = message.sticker?.width ?: 0
            val sh = message.sticker?.height ?: 0
            val srcW = if (sw > 0 && sh > 0) sw else bitmap.width.coerceAtLeast(1)
            val srcH = if (sw > 0 && sh > 0) sh else bitmap.height.coerceAtLeast(1)
            val scale = STICKER_MAX.toFloat() / max(srcW, srcH)
            val width = (srcW * scale).roundToInt().coerceIn(72, STICKER_MAX)
            val height = (srcH * scale).roundToInt().coerceIn(72, STICKER_MAX)
            return Content.Sticker(key = key, width = width, height = height)
        }

        private fun buildVoiceContent(message: ChatMessage): Content {
            val seconds = message.voice?.durationSeconds ?: 0
            val width = (116 + seconds.coerceIn(0, 40) * 4).coerceIn(120, 276)
            val label = if (seconds > 0) "语音 ${seconds}″" else "语音"
            return Content.Voice(width = width, height = VOICE_HEIGHT, label = label)
        }

        private suspend fun buildFileContent(app: AppContent): Content {
            val title = app.title.trim().ifBlank { "未命名文件" }
            val ext = app.fileExt.trim().uppercase(Locale.ROOT)
                .ifBlank { title.substringAfterLast('.', "").uppercase(Locale.ROOT) }
                .ifBlank { "文件" }
            val meta = listOf(ext, if (app.totalLen > 0) Formatters.formatBytes(app.totalLen) else "", "文件")
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            val thumbKey = existingThumbKey(app.thumbHash)
            return buildCardContent(
                title = title,
                body = "",
                quote = null,
                footer = meta,
                thumbKey = thumbKey,
                leadingIcon = if (thumbKey == null) ext.take(4) else null,
            )
        }

        private suspend fun buildAppContent(app: AppContent): Content? {
            val title = app.title.trim()
            val body = app.description.trim()
            val quote = app.quote?.let { q ->
                val who = q.senderName.trim()
                val snippet = q.snippet.trim()
                when {
                    who.isNotEmpty() && snippet.isNotEmpty() -> "$who: $snippet"
                    who.isNotEmpty() -> who
                    else -> snippet
                }
            }?.takeIf { it.isNotEmpty() }
            if (title.isEmpty() && body.isEmpty() && quote == null) return null
            val footer = listOf(app.label, app.source.trim()).filter { it.isNotBlank() }.distinct().joinToString(" · ")
            return buildCardContent(
                title = title,
                body = body,
                quote = quote,
                footer = footer,
                thumbKey = existingThumbKey(app.thumbHash),
                leadingIcon = null,
            )
        }

        private suspend fun existingThumbKey(hash: String?): String? {
            val clean = hash?.trim().orEmpty()
            if (clean.isEmpty()) return null
            val key = "img:$clean"
            return if (mediaStore?.bitmap(key) != null) key else null
        }

        private fun buildCardContent(
            title: String,
            body: String,
            quote: String?,
            footer: String,
            thumbKey: String?,
            leadingIcon: String?,
        ): Content.Card {
            val leadingExtra = if (leadingIcon != null) CARD_ICON + CARD_GAP else 0
            val thumbExtra = if (thumbKey != null) CARD_THUMB + CARD_GAP else 0
            val maxText = CARD_MAX_WIDTH - CARD_PAD * 2 - leadingExtra - thumbExtra
            var desired = 0
            if (title.isNotEmpty()) desired = max(desired, ceil(cardTitlePaint.measureText(title)).toInt())
            if (body.isNotEmpty()) desired = max(desired, ceil(cardBodyPaint.measureText(body)).toInt())
            if (footer.isNotEmpty()) desired = max(desired, ceil(cardFooterPaint.measureText(footer)).toInt())
            if (quote != null) desired = max(desired, ceil(cardQuotePaint.measureText(quote)).toInt() + QUOTE_PAD * 2)
            desired = desired.coerceIn(160, maxText)
            val width = desired + CARD_PAD * 2 + leadingExtra + thumbExtra

            val titleLayout = if (title.isNotEmpty()) {
                buildLayout(title, cardTitlePaint, desired, maxLines = 2, ellipsize = TextUtils.TruncateAt.END)
            } else {
                null
            }
            val bodyLayout = if (body.isNotEmpty()) {
                buildLayout(body, cardBodyPaint, desired, maxLines = 3, ellipsize = TextUtils.TruncateAt.END)
            } else {
                null
            }
            val quoteLayout = if (quote != null) {
                buildLayout(quote, cardQuotePaint, (desired - QUOTE_PAD * 2).coerceAtLeast(60), maxLines = 2, ellipsize = TextUtils.TruncateAt.END)
            } else {
                null
            }
            val quoteHeight = quoteLayout?.let { it.height + QUOTE_PAD * 2 } ?: 0

            var contentHeight = 0
            if (quoteLayout != null) contentHeight += quoteHeight
            if (titleLayout != null) {
                if (contentHeight > 0) contentHeight += CARD_GAP_SMALL
                contentHeight += titleLayout.height
            }
            if (bodyLayout != null) {
                if (contentHeight > 0) contentHeight += CARD_GAP_SMALL
                contentHeight += bodyLayout.height
            }
            if (footer.isNotEmpty()) {
                if (contentHeight > 0) contentHeight += 8
                contentHeight += CARD_FOOTER_LINE
            }
            val minSide = max(
                if (thumbKey != null) CARD_THUMB else 0,
                if (leadingIcon != null) CARD_ICON else 0,
            )
            contentHeight = max(contentHeight, minSide)
            return Content.Card(
                width = width,
                height = contentHeight + CARD_PAD * 2,
                title = titleLayout,
                body = bodyLayout,
                quote = quoteLayout,
                quoteHeight = quoteHeight,
                footer = footer,
                thumbKey = thumbKey,
                leadingIcon = leadingIcon,
            )
        }

        /**
         * 把 `[微笑]` 等内置表情标记替换为 ImageSpan，使 PNG 长图与 App 内一致显示表情图。
         * StaticLayout 手工绘制需要直接以 Bitmap 构造 ImageSpan（Drawable 构造的尺寸语义不同）。
         */
        @Suppress("DEPRECATION")
        private suspend fun buildEmojiText(text: String): CharSequence {
            val store = emojiStore ?: return text
            val catalog = store.catalog ?: return text
            val segments = catalog.split(text)
            if (segments.size == 1 && segments[0] is EmojiSegment.Text) return text
            val builder = SpannableStringBuilder()
            for (segment in segments) {
                when (segment) {
                    is EmojiSegment.Text -> builder.append(segment.text)
                    is EmojiSegment.Emoji -> {
                        val bitmap = store.bitmap(segment.ref)
                        if (bitmap == null) {
                            builder.append(segment.token)
                        } else {
                            val start = builder.length
                            builder.append("\uFFFC")
                            builder.setSpan(
                                ImageSpan(bitmap),
                                start,
                                builder.length,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                            )
                        }
                    }
                }
            }
            return builder
        }

        private fun buildLayout(
            text: CharSequence,
            paint: TextPaint,
            width: Int,
            alignment: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
            maxLines: Int = Int.MAX_VALUE,
            ellipsize: TextUtils.TruncateAt? = null,
        ): StaticLayout =
            StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(1))
                .setAlignment(alignment)
                .setIncludePad(false)
                .setLineSpacing(6f, 1f)
                .setBreakStrategy(LineBreaker.BREAK_STRATEGY_HIGH_QUALITY)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .apply {
                    if (maxLines != Int.MAX_VALUE) setMaxLines(maxLines)
                    if (ellipsize != null) setEllipsize(ellipsize)
                }
                .build()

        suspend fun drawPage(
            page: List<Block>,
            pageIndex: Int,
            totalPages: Int,
            generatedAt: Long,
            conversationCount: Int,
            totalMessages: Int,
            showPageNumber: Boolean,
        ): Bitmap {
            val first = pageIndex == 0
            val topBarHeight = if (first) FIRST_TOP_BAR else TOP_BAR
            val contentHeight = page.sumOf { it.height }
            val height = topBarHeight + PAGE_TOP_PAD + contentHeight + PAGE_BOTTOM_PAD + FOOTER_HEIGHT
            val bitmap = createBitmap(PAGE_WIDTH, height)
            val canvas = Canvas(bitmap)
            canvas.drawColor(BG_COLOR)
            drawTopBar(
                canvas = canvas,
                barHeight = topBarHeight,
                first = first,
                pageIndex = pageIndex,
                totalPages = totalPages,
                generatedAt = generatedAt,
                conversationCount = conversationCount,
                totalMessages = totalMessages,
                showPageNumber = showPageNumber,
            )
            var y = topBarHeight + PAGE_TOP_PAD
            for (block in page) {
                when (block) {
                    is Block.ConversationHeader -> drawConversationHeader(canvas, block, y)
                    is Block.Day -> drawDay(canvas, block, y)
                    is Block.System -> drawSystem(canvas, block, y)
                    is Block.Message -> drawMessage(canvas, block, y)
                }
                y += block.height
            }
            drawFooter(canvas, height)
            return bitmap
        }

        private fun drawTopBar(
            canvas: Canvas,
            barHeight: Int,
            first: Boolean,
            pageIndex: Int,
            totalPages: Int,
            generatedAt: Long,
            conversationCount: Int,
            totalMessages: Int,
            showPageNumber: Boolean,
        ) {
            barPaint.shader = LinearGradient(
                0f,
                0f,
                PAGE_WIDTH.toFloat(),
                barHeight.toFloat(),
                intArrayOf(BRAND_START, BRAND_MID, BRAND_END),
                null,
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, PAGE_WIDTH.toFloat(), barHeight.toFloat(), barPaint)
            barPaint.shader = null

            // 品牌标记
            fillPaint.color = Color.argb(46, 255, 255, 255)
            canvas.drawRoundRect(RectF(MARGIN.toFloat(), 40f, MARGIN + 44f, 84f), 13f, 13f, fillPaint)
            // 半透明品牌底只用于这一次绘制，恢复不透明以免影响后续带 shader 的气泡/头像。
            fillPaint.alpha = 255
            boldPaint.color = Color.WHITE
            boldPaint.textSize = 24f
            boldPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("微", MARGIN + 22f, 40f + 22f + 24f * 0.36f, boldPaint)
            boldPaint.textAlign = Paint.Align.LEFT
            textPaint.color = Color.WHITE
            textPaint.textSize = 24f
            canvas.drawText("微迹 WeTrace", MARGIN + 56f, 40f + 22f + 24f * 0.36f, textPaint)

            if (showPageNumber) {
                val label = "第 ${pageIndex + 1} / $totalPages 页"
                textPaint.color = Color.argb(220, 255, 255, 255)
                textPaint.textSize = 22f
                textPaint.textAlign = Paint.Align.RIGHT
                canvas.drawText(label, PAGE_WIDTH - MARGIN.toFloat(), 40f + 22f + 22f * 0.36f, textPaint)
                textPaint.textAlign = Paint.Align.LEFT
            }

            if (first) {
                boldPaint.color = Color.WHITE
                boldPaint.textSize = 46f
                canvas.drawText("微信聊天记录归档", MARGIN.toFloat(), 172f, boldPaint)
                textPaint.color = Color.argb(220, 255, 255, 255)
                textPaint.textSize = 22f
                val sub = "生成于 ${Formatters.formatDateTime(generatedAt)} · ${conversationCount} 个会话 · " +
                    "${Formatters.formatCount(totalMessages)} 条消息"
                canvas.drawText(sub, MARGIN.toFloat(), 222f, textPaint)
            }
        }

        private fun drawConversationHeader(canvas: Canvas, block: Block.ConversationHeader, top: Int) {
            val left = CONTENT_LEFT.toFloat()
            val right = (CONTENT_LEFT + CONTENT_WIDTH).toFloat()
            val cardBottom = top + CONV_CARD_HEIGHT
            val rect = RectF(left, top.toFloat(), right, cardBottom.toFloat())
            fillPaint.color = CARD_COLOR
            canvas.drawRoundRect(rect, 22f, 22f, fillPaint)
            strokePaint.color = LINE_COLOR
            strokePaint.strokeWidth = 1.5f
            canvas.drawRoundRect(rect, 22f, 22f, strokePaint)

            val avatarSize = 64
            drawAvatar(
                canvas = canvas,
                avatar = block.avatar,
                seed = block.conversation.talker,
                initial = AvatarPalette.initial(block.conversation.displayName, block.conversation.isGroup),
                x = left + 18f,
                y = top + (CONV_CARD_HEIGHT - avatarSize) / 2f,
                size = avatarSize,
                radius = 18f,
            )
            val textLeft = left + 18f + avatarSize + 16f
            val maxTextWidth = right - 18f - textLeft
            val name = TextUtils.ellipsize(
                block.conversation.displayName,
                TextPaint(boldPaint).apply { textSize = 30f; color = TEXT_COLOR },
                maxTextWidth,
                TextUtils.TruncateAt.END,
            ).toString()
            boldPaint.color = TEXT_COLOR
            boldPaint.textSize = 30f
            canvas.drawText(name, textLeft, top + 44f, boldPaint)
            textPaint.color = MUTED_COLOR
            textPaint.textSize = 20f
            val sub = "${Formatters.formatCount(block.conversation.messageCount)} 条消息 · " +
                (if (block.conversation.isGroup) "群聊" else "单聊")
            canvas.drawText(sub, textLeft, top + 76f, textPaint)
        }

        private fun drawDay(canvas: Canvas, block: Block.Day, top: Int) {
            textPaint.color = MUTED_COLOR
            textPaint.textSize = DAY_TEXT_SIZE
            val textWidth = textPaint.measureText(block.label)
            val pillWidth = textWidth + 34f
            val pillHeight = 40f
            val centerX = PAGE_WIDTH / 2f
            val pillTop = top + (DAY_HEIGHT - pillHeight) / 2f
            fillPaint.color = CHIP_COLOR
            canvas.drawRoundRect(
                RectF(centerX - pillWidth / 2f, pillTop, centerX + pillWidth / 2f, pillTop + pillHeight),
                pillHeight / 2f,
                pillHeight / 2f,
                fillPaint,
            )
            val baseline = pillTop + pillHeight / 2f + DAY_TEXT_SIZE * 0.36f
            canvas.drawText(block.label, centerX - textWidth / 2f, baseline, textPaint)
        }

        private fun drawSystem(canvas: Canvas, block: Block.System, top: Int) {
            val centerX = PAGE_WIDTH / 2f
            val pillTop = top + 8f
            fillPaint.color = CHIP_COLOR
            canvas.drawRoundRect(
                RectF(centerX - block.pillWidth / 2f, pillTop, centerX + block.pillWidth / 2f, pillTop + block.pillHeight),
                18f,
                18f,
                fillPaint,
            )
            canvas.withTranslation((PAGE_WIDTH - block.layout.width) / 2f, pillTop + 8f) {
                block.layout.draw(this)
            }
        }

        private suspend fun drawMessage(canvas: Canvas, block: Block.Message, top: Int) {
            val own = block.message.isSend
            val contentLeft = CONTENT_LEFT.toFloat()
            val contentRight = (CONTENT_LEFT + CONTENT_WIDTH).toFloat()
            if (!block.continuation) {
                val avatarX = if (own) contentRight - AVATAR_SIZE else contentLeft
                drawAvatar(
                    canvas = canvas,
                    avatar = block.avatar,
                    seed = block.avatarSeed,
                    initial = block.avatarInitial,
                    x = avatarX,
                    y = top.toFloat(),
                    size = AVATAR_SIZE,
                    radius = AVATAR_RADIUS,
                )
            }
            val bodyLeft = if (own) contentLeft else contentLeft + AVATAR_SIZE + AVATAR_GAP
            val bodyRight = if (own) contentRight - AVATAR_SIZE - AVATAR_GAP else contentRight
            val contentTop: Float
            if (block.continuation) {
                contentTop = top + CONTINUATION_GAP / 2f
            } else {
                metaPaint.color = MUTED_COLOR
                metaPaint.textSize = META_SIZE
                val metaBaseline = top + META_SIZE + 2f
                if (own) {
                    val width = metaPaint.measureText(block.metaText)
                    canvas.drawText(block.metaText, bodyRight - width, metaBaseline, metaPaint)
                } else {
                    canvas.drawText(block.metaText, bodyLeft, metaBaseline, metaPaint)
                }
                contentTop = top + META_HEIGHT.toFloat()
            }

            when (val content = block.content) {
                is Content.Text -> {
                    val bubbleLeft = if (own) bodyRight - content.width else bodyLeft
                    drawBubble(canvas, bubbleLeft, contentTop, content.width, content.height, own)
                    canvas.withTranslation(bubbleLeft + BUBBLE_PAD_X, contentTop + BUBBLE_PAD_Y) {
                        content.layout.draw(this)
                    }
                }
                is Content.Image -> {
                    val left = if (own) bodyRight - content.width else bodyLeft
                    val rect = RectF(left, contentTop, left + content.width, contentTop + content.height)
                    val bitmap = mediaStore?.bitmap(content.key)
                    if (bitmap != null) {
                        fillPaint.color = CARD_COLOR
                        canvas.drawRoundRect(rect, BUBBLE_RADIUS, BUBBLE_RADIUS, fillPaint)
                        drawCenterCrop(canvas, bitmap, rect, BUBBLE_RADIUS)
                        strokePaint.color = LINE_COLOR
                        strokePaint.strokeWidth = 1.5f
                        canvas.drawRoundRect(rect, BUBBLE_RADIUS, BUBBLE_RADIUS, strokePaint)
                    } else {
                        drawFallbackBubble(canvas, rect, "[图片]", own)
                    }
                }
                is Content.Video -> {
                    val left = if (own) bodyRight - content.width else bodyLeft
                    val rect = RectF(left, contentTop, left + content.width, contentTop + content.height)
                    val bitmap = mediaStore?.bitmap(content.key)
                    if (bitmap != null) {
                        fillPaint.color = Color.BLACK
                        canvas.drawRoundRect(rect, BUBBLE_RADIUS, BUBBLE_RADIUS, fillPaint)
                        drawCenterCrop(canvas, bitmap, rect, BUBBLE_RADIUS)
                        val cx = rect.centerX()
                        val cy = rect.centerY()
                        fillPaint.color = Color.argb(110, 0, 0, 0)
                        canvas.drawCircle(cx, cy, 28f, fillPaint)
                        fillPaint.color = Color.WHITE
                        val play = Path().apply {
                            moveTo(cx - 8f, cy - 12f)
                            lineTo(cx + 14f, cy)
                            lineTo(cx - 8f, cy + 12f)
                            close()
                        }
                        canvas.drawPath(play, fillPaint)
                        content.duration?.let { label ->
                            metaPaint.color = Color.WHITE
                            metaPaint.textSize = 17f
                            val textWidth = metaPaint.measureText(label)
                            val chipWidth = textWidth + 18f
                            val chipHeight = 24f
                            val chipRect = RectF(
                                rect.right - chipWidth - 10f,
                                rect.bottom - chipHeight - 10f,
                                rect.right - 10f,
                                rect.bottom - 10f,
                            )
                            fillPaint.color = Color.argb(128, 0, 0, 0)
                            canvas.drawRoundRect(chipRect, 12f, 12f, fillPaint)
                            canvas.drawText(label, chipRect.left + 9f, chipRect.centerY() + 17f * 0.36f, metaPaint)
                        }
                        strokePaint.color = LINE_COLOR
                        strokePaint.strokeWidth = 1.5f
                        canvas.drawRoundRect(rect, BUBBLE_RADIUS, BUBBLE_RADIUS, strokePaint)
                    } else {
                        drawFallbackBubble(canvas, rect, "[视频]", own)
                    }
                }
                is Content.Sticker -> {
                    val left = if (own) bodyRight - content.width else bodyLeft
                    val rect = RectF(left, contentTop, left + content.width, contentTop + content.height)
                    val bitmap = mediaStore?.bitmap(content.key)
                    if (bitmap != null) {
                        canvas.drawBitmap(bitmap, null, rect, avatarBitmapPaint)
                    } else {
                        drawFallbackBubble(canvas, rect, "[表情]", own)
                    }
                }
                is Content.Voice -> {
                    val left = if (own) bodyRight - content.width else bodyLeft
                    drawBubble(canvas, left, contentTop, content.width, content.height, own)
                    val tint = if (own) Color.WHITE else TEXT_COLOR
                    drawVoiceIcon(canvas, left + 24f, contentTop + content.height / 2f, tint)
                    metaPaint.color = tint
                    metaPaint.textSize = 21f
                    canvas.drawText(
                        content.label,
                        left + 46f,
                        contentTop + content.height / 2f + 21f * 0.36f,
                        metaPaint,
                    )
                }
                is Content.Card -> drawCard(canvas, content, own, bodyLeft, bodyRight, contentTop)
            }
        }

        private suspend fun drawCard(
            canvas: Canvas,
            card: Content.Card,
            own: Boolean,
            bodyLeft: Float,
            bodyRight: Float,
            top: Float,
        ) {
            val left = if (own) bodyRight - card.width else bodyLeft
            val rect = RectF(left, top, left + card.width, top + card.height)
            fillPaint.color = CARD_COLOR
            canvas.drawRoundRect(rect, 20f, 20f, fillPaint)
            strokePaint.color = LINE_COLOR
            strokePaint.strokeWidth = 1.5f
            canvas.drawRoundRect(rect, 20f, 20f, strokePaint)

            val leadingExtra = if (card.leadingIcon != null) CARD_ICON + CARD_GAP else 0
            val thumbExtra = if (card.thumbKey != null) CARD_THUMB + CARD_GAP else 0
            val textLeft = left + CARD_PAD + leadingExtra
            val textWidth = card.width - CARD_PAD * 2 - leadingExtra - thumbExtra
            val startY = top + CARD_PAD
            var y = startY
            if (card.quote != null) {
                val quoteRect = RectF(textLeft, y, textLeft + textWidth, y + card.quoteHeight)
                fillPaint.color = CHIP_COLOR
                canvas.drawRoundRect(quoteRect, 12f, 12f, fillPaint)
                canvas.withTranslation(textLeft + QUOTE_PAD, y + QUOTE_PAD) {
                    card.quote.draw(this)
                }
                y += card.quoteHeight
            }
            if (card.title != null) {
                if (y > startY) y += CARD_GAP_SMALL
                canvas.withTranslation(textLeft, y) {
                    card.title.draw(this)
                }
                y += card.title.height
            }
            if (card.body != null) {
                if (y > startY) y += CARD_GAP_SMALL
                canvas.withTranslation(textLeft, y) {
                    card.body.draw(this)
                }
                y += card.body.height
            }
            if (card.footer.isNotEmpty()) {
                if (y > startY) y += 8
                metaPaint.color = MUTED_COLOR
                metaPaint.textSize = 17f
                canvas.drawText(card.footer, textLeft, y + 17f, metaPaint)
            }
            card.leadingIcon?.let { label ->
                val iconRect = RectF(left + CARD_PAD, startY, left + CARD_PAD + CARD_ICON, startY + CARD_ICON)
                fillPaint.color = ICON_BG_COLOR
                canvas.drawRoundRect(iconRect, 12f, 12f, fillPaint)
                boldPaint.color = ICON_TEXT_COLOR
                boldPaint.textAlign = Paint.Align.CENTER
                var size = if (label.length <= 3) 14f else 11f
                boldPaint.textSize = size
                while (boldPaint.measureText(label) > 36f && size > 8f) {
                    size -= 1f
                    boldPaint.textSize = size
                }
                canvas.drawText(label, iconRect.centerX(), iconRect.centerY() + size * 0.36f, boldPaint)
                boldPaint.textAlign = Paint.Align.LEFT
            }
            card.thumbKey?.let { key ->
                val thumbRect = RectF(
                    left + card.width - CARD_PAD - CARD_THUMB,
                    startY,
                    left + card.width - CARD_PAD,
                    startY + CARD_THUMB,
                )
                val bitmap = mediaStore?.bitmap(key)
                if (bitmap != null) {
                    drawCenterCrop(canvas, bitmap, thumbRect, 12f)
                } else {
                    fillPaint.color = CHIP_COLOR
                    canvas.drawRoundRect(thumbRect, 12f, 12f, fillPaint)
                }
            }
        }

        private fun drawBubble(canvas: Canvas, left: Float, top: Float, width: Int, height: Int, own: Boolean) {
            val rect = RectF(left, top, left + width, top + height)
            if (own) {
                fillPaint.alpha = 255
                fillPaint.shader = LinearGradient(
                    rect.left,
                    rect.top,
                    rect.right,
                    rect.bottom,
                    ME_COLOR_1,
                    ME_COLOR_2,
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRoundRect(rect, BUBBLE_RADIUS, BUBBLE_RADIUS, fillPaint)
                fillPaint.shader = null
            } else {
                fillPaint.color = CARD_COLOR
                canvas.drawRoundRect(rect, BUBBLE_RADIUS, BUBBLE_RADIUS, fillPaint)
                strokePaint.color = LINE_COLOR
                strokePaint.strokeWidth = 1.5f
                canvas.drawRoundRect(rect, BUBBLE_RADIUS, BUBBLE_RADIUS, strokePaint)
            }
        }

        private fun drawFallbackBubble(canvas: Canvas, rect: RectF, text: String, own: Boolean) {
            drawBubble(canvas, rect.left, rect.top, rect.width().roundToInt(), rect.height().roundToInt(), own)
            metaPaint.color = if (own) Color.WHITE else TEXT_COLOR
            metaPaint.textSize = 22f
            val textWidth = metaPaint.measureText(text)
            canvas.drawText(
                text,
                rect.left + (rect.width() - textWidth) / 2f,
                rect.centerY() + 22f * 0.36f,
                metaPaint,
            )
        }

        private fun drawVoiceIcon(canvas: Canvas, cx: Float, cy: Float, color: Int) {
            fillPaint.color = color
            fillPaint.alpha = 255
            fillPaint.shader = null
            val body = Path().apply {
                moveTo(cx - 10f, cy - 4f)
                lineTo(cx - 5f, cy - 4f)
                lineTo(cx + 1f, cy - 9f)
                lineTo(cx + 1f, cy + 9f)
                lineTo(cx - 5f, cy + 4f)
                lineTo(cx - 10f, cy + 4f)
                close()
            }
            canvas.drawPath(body, fillPaint)
            strokePaint.color = color
            strokePaint.strokeWidth = 2f
            canvas.drawArc(RectF(cx - 1f, cy - 7f, cx + 9f, cy + 7f), -50f, 100f, false, strokePaint)
            canvas.drawArc(RectF(cx - 4f, cy - 11f, cx + 13f, cy + 11f), -50f, 100f, false, strokePaint)
        }

        /** 居中裁剪绘制位图到圆角矩形（等价于 SVG 的 preserveAspectRatio="xMidYMid slice"）。 */
        private fun drawCenterCrop(canvas: Canvas, bitmap: Bitmap, dst: RectF, radius: Float) {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return
            val bw = bitmap.width.toFloat()
            val bh = bitmap.height.toFloat()
            val dstRatio = dst.width() / dst.height().coerceAtLeast(1f)
            val srcRatio = bw / bh
            val src: Rect
            if (srcRatio > dstRatio) {
                val cropW = bh * dstRatio
                val left = ((bw - cropW) / 2f).roundToInt().coerceIn(0, bitmap.width - 1)
                val right = (left + cropW.roundToInt()).coerceIn(left + 1, bitmap.width)
                src = Rect(left, 0, right, bitmap.height)
            } else {
                val cropH = bw / dstRatio
                val top = ((bh - cropH) / 2f).roundToInt().coerceIn(0, bitmap.height - 1)
                val bottom = (top + cropH.roundToInt()).coerceIn(top + 1, bitmap.height)
                src = Rect(0, top, bitmap.width, bottom)
            }
            val path = Path().apply { addRoundRect(dst, radius, radius, Path.Direction.CW) }
            canvas.withClip(path) {
                drawBitmap(bitmap, src, dst, avatarBitmapPaint)
            }
        }

        private fun drawAvatar(
            canvas: Canvas,
            avatar: Bitmap?,
            seed: String,
            initial: String,
            x: Float,
            y: Float,
            size: Int,
            radius: Float,
        ) {
            val rect = RectF(x, y, x + size, y + size)
            val path = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
            canvas.withClip(path) {
                if (avatar != null && !avatar.isRecycled) {
                    val side = min(avatar.width, avatar.height)
                    val src = Rect(
                        (avatar.width - side) / 2,
                        (avatar.height - side) / 2,
                        (avatar.width + side) / 2,
                        (avatar.height + side) / 2,
                    )
                    drawBitmap(avatar, src, rect, avatarBitmapPaint)
                } else {
                    val (start, end) = AvatarPalette.colorsFor(seed)
                    fillPaint.alpha = 255
                    fillPaint.shader = LinearGradient(
                        x,
                        y,
                        x + size,
                        y + size,
                        start.toInt(),
                        end.toInt(),
                        Shader.TileMode.CLAMP,
                    )
                    drawRect(rect, fillPaint)
                    fillPaint.shader = null
                    initialPaint.textSize = size * 0.4f
                    initialPaint.color = Color.WHITE
                    drawText(initial, x + size / 2f, y + size / 2f + initialPaint.textSize * 0.36f, initialPaint)
                }
            }
        }

        private fun drawFooter(canvas: Canvas, pageHeight: Int) {
            textPaint.color = MUTED_COLOR
            textPaint.textSize = 19f
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(
                "由微迹在本地生成 · 未上传任何数据 · 原始数据库未被修改",
                PAGE_WIDTH / 2f,
                pageHeight - 26f,
                textPaint,
            )
            textPaint.textAlign = Paint.Align.LEFT
        }
    }

    private fun Bitmap.toPngBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    /**
     * PNG 导出用媒体位图缓存：通过 [ExportMediaStore] 读取图片缩略图、视频封面、表情包首帧与应用缩略图，
     * 按 LRU 解码并缓存（上限 [MAX_CACHED_BITMAPS] 张，超出时回收最久未使用的位图）。
     */
    private class PngMediaStore(media: MediaRepository?) {
        private val exportStore = ExportMediaStore(media, null)
        private val stickerUrls = HashMap<String, List<String>>()
        private val cache = object : LinkedHashMap<String, Bitmap?>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap?>?): Boolean {
                if (size <= MAX_CACHED_BITMAPS) return false
                eldest?.value?.let { if (!it.isRecycled) it.recycle() }
                return true
            }
        }

        fun registerSticker(md5: String, remoteUrls: List<String>) {
            if (remoteUrls.isNotEmpty()) stickerUrls[md5] = remoteUrls
        }

        suspend fun bitmap(key: String?): Bitmap? {
            if (key.isNullOrEmpty()) return null
            if (cache.containsKey(key)) return cache[key]
            val decoded = runCatching { load(key) }.getOrNull()
            cache[key] = decoded
            return decoded
        }

        private suspend fun load(key: String): Bitmap? {
            val bytes = when {
                key.startsWith("img:") -> exportStore.imageBytes(key.removePrefix("img:"))
                key.startsWith("vid:") -> exportStore.videoCoverBytes(key.removePrefix("vid:"))
                key.startsWith("stk:") -> {
                    val md5 = key.removePrefix("stk:")
                    exportStore.stickerBytes(md5, stickerUrls[md5].orEmpty())
                }
                else -> null
            } ?: return null
            return decode(bytes)
        }

        private fun decode(bytes: ByteArray): Bitmap? {
            if (bytes.isEmpty()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
            val maxSide = max(bounds.outWidth, bounds.outHeight)
            var sample = 1
            if (maxSide > 0) {
                while (maxSide / sample > MAX_DECODE_DIM) sample *= 2
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }.getOrNull()
        }

        fun recycle() {
            cache.values.forEach { bmp -> if (bmp != null && !bmp.isRecycled) bmp.recycle() }
            cache.clear()
        }

        companion object {
            const val MAX_CACHED_BITMAPS = 48
            const val MAX_DECODE_DIM = 720
        }
    }

    /** 按导出字号缩放并缓存内置表情位图（原始位图由 MediaRepository 缓存，这里只管理缩放副本）。 */
    private class PngEmojiStore(
        private val media: MediaRepository?,
        val catalog: EmojiCatalog?,
        private val sizePx: Int,
    ) {
        private val cache = HashMap<String, Bitmap?>()

        suspend fun bitmap(ref: EmojiRef): Bitmap? {
            if (cache.containsKey(ref.key)) return cache[ref.key]
            val source = runCatching { media?.emojiBitmap(ref) }.getOrNull()
            val scaled = source?.let { bmp ->
                if (bmp.width == sizePx && bmp.height == sizePx) {
                    bmp
                } else {
                    runCatching { bmp.scale(sizePx, sizePx) }.getOrNull()
                }
            }
            cache[ref.key] = scaled
            return scaled
        }

        fun recycle() {
            cache.values.forEach { bmp -> if (bmp != null && !bmp.isRecycled) bmp.recycle() }
            cache.clear()
        }
    }

    companion object {
        const val PAGE_WIDTH = 720
        const val MARGIN = 24
        const val CONTENT_LEFT = MARGIN
        const val CONTENT_WIDTH = PAGE_WIDTH - MARGIN * 2
        const val PAGE_TOP_PAD = 18
        const val PAGE_BOTTOM_PAD = 18
        const val TOP_BAR = 124
        const val FIRST_TOP_BAR = 250
        const val FOOTER_HEIGHT = 58

        const val AVATAR_SIZE = 56
        const val AVATAR_RADIUS = 16f
        const val AVATAR_GAP = 14
        const val META_HEIGHT = 34
        const val META_SIZE = 20f
        const val TEXT_SIZE = 27f
        const val EMOJI_SIZE_PX = 36
        const val BUBBLE_PAD_X = 18
        const val BUBBLE_PAD_Y = 16
        const val BUBBLE_RADIUS = 22f
        const val MIN_BUBBLE_WIDTH = 84
        const val MESSAGE_GAP = 20
        const val CONTINUATION_GAP = 10

        /** 气泡文本最大宽度 = 内容宽 - 头像 - 间距 - 左右内边距。 */
        const val TEXT_MAX_WIDTH = CONTENT_WIDTH - AVATAR_SIZE - AVATAR_GAP - BUBBLE_PAD_X * 2
        const val DAY_HEIGHT = 66
        const val DAY_TEXT_SIZE = 21f
        const val CONV_CARD_HEIGHT = 96
        const val CONV_HEADER_HEIGHT = CONV_CARD_HEIGHT + 26

        /** 文本气泡每块最大字符数；超过时拆成多个续排块，保证长消息完整显示且单块高度可控。 */
        const val MAX_CHUNK_CHARS = 1200

        const val MEDIA_WIDTH = 300
        const val MEDIA_VIDEO_HEIGHT = 169
        const val STICKER_MAX = 150
        const val VOICE_HEIGHT = 54

        const val CARD_MAX_WIDTH = 420
        const val CARD_PAD = 18
        const val CARD_THUMB = 64
        const val CARD_ICON = 44
        const val CARD_GAP = 12
        const val CARD_GAP_SMALL = 6
        const val CARD_FOOTER_LINE = 24
        const val QUOTE_PAD = 10

        /** 单页内容区高度上限（px）；超出则分页为下一张长图（页数不设上限）。 */
        const val PAGE_CONTENT_MAX_HEIGHT = 9000

        /** 预览页：最多 3 个会话、每会话 24 条消息，内容高度限制 3200px。 */
        const val PREVIEW_MAX_CONVERSATIONS = 3
        const val PREVIEW_MESSAGES_PER_CONVERSATION = 24
        const val PREVIEW_MAX_HEIGHT = 3200

        private val BG_COLOR = 0xFFF5F6F0.toInt()
        private val CARD_COLOR = 0xFFFFFFFF.toInt()
        private val LINE_COLOR = 0xFFE2E9E3.toInt()
        private val TEXT_COLOR = 0xFF1B2420.toInt()
        private val MUTED_COLOR = 0xFF6E7A73.toInt()
        private val CHIP_COLOR = 0xFFEEF2EC.toInt()
        private val CARD_BODY_COLOR = 0xFF4E5A54.toInt()
        private val CARD_QUOTE_COLOR = 0xFF5A6660.toInt()
        private val ICON_BG_COLOR = 0xFFE6F0EA.toInt()
        private val ICON_TEXT_COLOR = 0xFF0F6B57.toInt()
        private val BRAND_START = 0xFF0A473B.toInt()
        private val BRAND_MID = 0xFF0F6B57.toInt()
        private val BRAND_END = 0xFF248A72.toInt()
        private val ME_COLOR_1 = 0xFF0F6B57.toInt()
        private val ME_COLOR_2 = 0xFF1D8A71.toInt()

        /**
         * 把超长文本按自然边界拆成不超过 [maxChars] 的块：
         * 优先在换行处切分，其次句读标点、空格，最后才硬切；并避免把 `[微笑]` 这类表情标记切断。
         */
        fun splitTextChunks(text: String, maxChars: Int): List<String> {
            if (text.length <= maxChars) return listOf(text)
            val chunks = ArrayList<String>()
            var start = 0
            while (start < text.length) {
                val hardEnd = min(text.length, start + maxChars)
                if (hardEnd >= text.length) {
                    chunks += text.substring(start)
                    break
                }
                val windowStart = start + maxChars / 2
                var cut = text.lastIndexOf('\n', hardEnd - 1)
                if (cut < windowStart) cut = -1
                if (cut < 0) {
                    for (i in hardEnd - 1 downTo windowStart) {
                        if (text[i] in "。！？；，、.!?;,") {
                            cut = i + 1
                            break
                        }
                    }
                }
                if (cut < 0) {
                    for (i in hardEnd - 1 downTo windowStart) {
                        if (text[i] == ' ' || text[i] == '\t') {
                            cut = i + 1
                            break
                        }
                    }
                }
                if (cut < 0) cut = hardEnd
                val open = text.lastIndexOf('[', cut - 1)
                val close = text.lastIndexOf(']', cut - 1)
                if (open > close && cut - open < 12 && open > start) cut = open
                if (cut <= start) cut = hardEnd
                chunks += text.substring(start, cut)
                start = cut
            }
            return chunks
        }
    }
}
