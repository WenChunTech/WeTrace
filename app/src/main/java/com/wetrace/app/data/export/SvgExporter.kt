package com.wetrace.app.data.export

import android.graphics.Paint
import android.graphics.Typeface
import com.wetrace.app.data.db.ChatDatabase
import com.wetrace.app.data.media.EmojiCatalog
import com.wetrace.app.data.media.EmojiSegment
import com.wetrace.app.data.media.MediaRepository
import com.wetrace.app.data.model.ChatMessage
import com.wetrace.app.data.model.ExportConversation
import com.wetrace.app.data.model.MessageFilter
import com.wetrace.app.data.model.MessageKind
import com.wetrace.app.data.remote.RemoteMediaUploader
import com.wetrace.app.util.AvatarPalette
import com.wetrace.app.util.Formatters
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.BufferedWriter
import java.io.File
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.time.LocalDate
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 生成单文件 SVG 矢量聊天归档：
 * - 纯矢量气泡、文字与日期分隔，头像 / 内置表情 / 图片缩略图 / 表情包默认以 data URI 内嵌；
 * - 配置了媒体服务器时改用远程 URL（同一资源只上传一次），上传失败自动回退内嵌；
 * - 在浏览器（或应用内 WebView 预览）中打开时，顶部工具栏支持“切换会话”和关键词搜索，
 *   由内嵌脚本对会话分组重新排版，整张 SVG 的高度随之伸缩；
 * - 在不支持脚本的图片查看器里，仍是一张完整的多会话长图。
 */
class SvgExporter(
    private val mediaRepository: MediaRepository? = null,
    private val tempDir: File? = null,
    private val remote: RemoteMediaUploader? = null,
) : ChatExporter {

    override suspend fun write(
        database: ChatDatabase,
        conversations: List<ExportConversation>,
        filter: MessageFilter,
        generatedAt: Long,
        output: OutputStream,
        onProgress: (done: Int, total: Int) -> Unit,
    ): ExportResult {
        val total = conversations.sumOf { it.messageCount }
        val avatars = AvatarStore(mediaRepository, database, remote)
        val mediaStore = ExportMediaStore(mediaRepository, remote)
        val catalog: EmojiCatalog? = mediaStore.catalog()
        val state = SvgState()
        val measurer = SvgTextMeasurer()

        val menuHtml = buildMenu(conversations, avatars, total)

        val dir = tempDir ?: File(System.getProperty("java.io.tmpdir") ?: ".")
        runCatching { dir.mkdirs() }
        val bodyFile = File.createTempFile("wetrace_svg_", ".body", dir)
        var done = 0
        var y = CONTENT_TOP
        try {
            BufferedWriter(
                OutputStreamWriter(bodyFile.outputStream().buffered(64 * 1024), Charsets.UTF_8),
                64 * 1024,
            ).use { body ->
                conversations.forEachIndexed { index, conversation ->
                    currentCoroutineContext().ensureActive()
                    val header = buildConversationHeader(index, conversation, avatars, state, measurer)
                    writeBlock(body, header, y)
                    y += header.height

                    var lastDay: LocalDate? = null
                    database.forEachMessageAwait(conversation.talker, filter, generatedAt) { message ->
                        val day = Formatters.dayKey(message.timestamp)
                        if (day != lastDay) {
                            val dayBlock = buildDayBlock(index, Formatters.formatDayFull(message.timestamp), measurer)
                            writeBlock(body, dayBlock, y)
                            y += dayBlock.height
                            lastDay = day
                        }
                        val block = buildMessageBlock(
                            convIndex = index,
                            message = message,
                            isGroup = conversation.isGroup,
                            avatars = avatars,
                            mediaStore = mediaStore,
                            catalog = catalog,
                            state = state,
                            measurer = measurer,
                        )
                        writeBlock(body, block, y)
                        y += block.height
                        done++
                        if (done % 25 == 0) {
                            currentCoroutineContext().ensureActive()
                            onProgress(done, total)
                        }
                    }
                    onProgress(done, total)
                }
            }

            val footerY = y
            val totalHeight = y + FOOTER_HEIGHT + BOTTOM_PAD
            val writer = PrintWriter(
                BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8), 64 * 1024),
                false,
            )
            writer.print("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            writer.print(
                "<svg id=\"wt\" xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\" " +
                    "width=\"$PAGE_WIDTH\" height=\"$totalHeight\" viewBox=\"0 0 $PAGE_WIDTH $totalHeight\">\n",
            )
            writer.print("<title>微迹 · 微信聊天记录归档</title>\n")
            writer.print("<defs>\n")
            writer.print(STATIC_DEFS)
            writer.print(state.defs)
            writer.print("</defs>\n")
            writer.print("<style>\n")
            writer.print(SVG_STYLE)
            writer.print("\n</style>\n")
            writer.print("<rect id=\"bg\" x=\"0\" y=\"0\" width=\"$PAGE_WIDTH\" height=\"$totalHeight\" fill=\"$BG_COLOR\"/>\n")
            writer.print(buildHero(conversations.size, total, generatedAt))
            writer.print(buildToolbar(total))
            writer.print("<g id=\"content\">\n")
            bodyFile.inputStream().bufferedReader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(64 * 1024)
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    writer.write(buffer, 0, count)
                }
            }
            writer.print("</g>\n")
            writer.print(
                "<g id=\"empty\" display=\"none\">" +
                    "<rect x=\"200\" y=\"0\" width=\"320\" height=\"58\" rx=\"29\" fill=\"$CHIP_COLOR\"/>" +
                    "<text x=\"360\" y=\"37\" text-anchor=\"middle\" font-size=\"20\" fill=\"$MUTED_COLOR\">没有找到匹配的消息</text></g>\n",
            )
            val remoteUsed = remote?.hasSucceeded() == true
            val footerText = if (remoteUsed) {
                "由微迹生成 · 非文本媒体托管在你的媒体服务器 · 聊天文本未上传 · 原始数据库未被修改"
            } else {
                "由微迹在本地生成 · 未上传任何数据 · 原始数据库未被修改"
            }
            writer.print(
                "<g id=\"footer\" transform=\"translate(0,$footerY)\">" +
                    "<text x=\"360\" y=\"38\" text-anchor=\"middle\" font-size=\"17\" fill=\"$MUTED_COLOR\">" +
                    ExportSupport.xmlEscape(footerText) + "</text></g>\n",
            )
            writer.print("<g id=\"overlay\">\n")
            writer.print(
                "<foreignObject id=\"menuWrap\" x=\"$MARGIN\" y=\"${TOOLBAR_BOTTOM + 6}\" width=\"$CONTENT_WIDTH\" height=\"420\" display=\"none\">\n",
            )
            writer.print(menuHtml)
            writer.print("\n</foreignObject>\n</g>\n")
            writer.print("<script type=\"text/javascript\"><![CDATA[\n")
            writer.print(SVG_SCRIPT)
            writer.print("\n]]></script>\n</svg>\n")
            writer.flush()
        } finally {
            bodyFile.delete()
            avatars.recycle()
        }
        return ExportResult(messageCount = done, conversationCount = conversations.size)
    }

    // ---------------------------------------------------------------- 固定框架

    private fun buildHero(conversationCount: Int, totalMessages: Int, generatedAt: Long): String = buildString {
        append("<g id=\"hero\">\n")
        append("<rect x=\"0\" y=\"0\" width=\"$PAGE_WIDTH\" height=\"$HERO_HEIGHT\" fill=\"url(#heroGrad)\"/>\n")
        append("<circle cx=\"642\" cy=\"10\" r=\"150\" fill=\"#FFFFFF\" fill-opacity=\"0.055\"/>\n")
        append("<circle cx=\"84\" cy=\"196\" r=\"96\" fill=\"#FFFFFF\" fill-opacity=\"0.04\"/>\n")
        append("<rect x=\"$MARGIN\" y=\"28\" width=\"40\" height=\"40\" rx=\"12\" fill=\"#FFFFFF\" fill-opacity=\"0.16\"/>\n")
        append("<text x=\"44\" y=\"56\" text-anchor=\"middle\" font-size=\"22\" font-weight=\"700\" fill=\"#FFFFFF\">微</text>\n")
        append("<text x=\"76\" y=\"55\" font-size=\"21\" fill=\"#FFFFFF\" fill-opacity=\"0.9\" letter-spacing=\"1.5\">微迹 WeTrace</text>\n")
        append("<text x=\"$MARGIN\" y=\"112\" font-size=\"38\" font-weight=\"700\" fill=\"#FFFFFF\">微信聊天记录归档</text>\n")
        val sub = "生成于 ${Formatters.formatDateTime(generatedAt)} · $conversationCount 个会话 · " +
            "${Formatters.formatCount(totalMessages)} 条消息"
        append("<text x=\"$MARGIN\" y=\"146\" font-size=\"18\" fill=\"#FFFFFF\" fill-opacity=\"0.86\">")
        append(ExportSupport.xmlEscape(sub))
        append("</text>\n</g>\n")
    }

    private fun buildToolbar(totalMessages: Int): String = buildString {
        append("<g id=\"toolbar\">\n")
        append("<rect x=\"0\" y=\"$HERO_HEIGHT\" width=\"$PAGE_WIDTH\" height=\"$TOOLBAR_HEIGHT\" fill=\"$BG_COLOR\"/>\n")
        append("<line x1=\"0\" y1=\"${TOOLBAR_BOTTOM - 0.5f}\" x2=\"$PAGE_WIDTH\" y2=\"${TOOLBAR_BOTTOM - 0.5f}\" stroke=\"$LINE_COLOR\" stroke-width=\"1\"/>\n")
        append("<foreignObject x=\"$MARGIN\" y=\"${TOOLBAR_TOP + 14}\" width=\"380\" height=\"48\">\n")
        append("<div xmlns=\"http://www.w3.org/1999/xhtml\" style=\"width:100%;height:100%;margin:0;padding:0;\">")
        append("<input id=\"q\" class=\"wt-input\" type=\"search\" placeholder=\"搜索消息或发送者…\" autocomplete=\"off\"/>")
        append("</div>\n</foreignObject>\n")
        append("<g id=\"convBtn\" class=\"wt-btn\" role=\"button\" tabindex=\"0\" aria-expanded=\"false\">\n")
        append("<rect x=\"416\" y=\"${TOOLBAR_TOP + 14}\" width=\"196\" height=\"48\" rx=\"14\" fill=\"#FFFFFF\" stroke=\"$LINE_COLOR\" stroke-width=\"1\"/>\n")
        append("<text id=\"convLabel\" x=\"430\" y=\"${TOOLBAR_TOP + 44}\" font-size=\"16\" font-weight=\"600\" fill=\"$TEXT_COLOR\">全部会话</text>\n")
        append("<path d=\"M588 ${TOOLBAR_TOP + 34} l6 7 l6 -7\" fill=\"none\" stroke=\"$MUTED_COLOR\" stroke-width=\"2.2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"/>\n")
        append("</g>\n")
        append(
            "<text id=\"count\" x=\"696\" y=\"${TOOLBAR_TOP + 44}\" text-anchor=\"end\" font-size=\"15\" fill=\"$MUTED_COLOR\">" +
                "共 ${Formatters.formatCount(totalMessages)} 条</text>\n",
        )
        append("</g>\n")
    }

    private suspend fun buildMenu(
        conversations: List<ExportConversation>,
        avatars: AvatarStore,
        totalMessages: Int,
    ): String = buildString {
        append("<div xmlns=\"http://www.w3.org/1999/xhtml\" id=\"menu\" class=\"wt-menu\">\n")
        append("<button type=\"button\" class=\"wt-item active\" data-conv=\"-1\" data-name=\"全部会话\">")
        append("<span class=\"av\" style=\"background:linear-gradient(135deg,#0F6B57,#2FA98C);font-size:13px;\">全</span>")
        append("<span class=\"txt\"><span class=\"nm\">全部会话</span><span class=\"mt\">")
        append("${conversations.size} 个会话 · ${Formatters.formatCount(totalMessages)} 条消息")
        append("</span></span><span class=\"ck\">✓</span></button>\n")
        conversations.forEachIndexed { index, conversation ->
            val uri = avatars.uri(conversation.talker)
            append("<button type=\"button\" class=\"wt-item\" data-conv=\"$index\" data-name=\"")
            append(ExportSupport.xmlEscape(conversation.displayName))
            append("\">")
            if (uri != null) {
                append("<img class=\"av\" src=\"${ExportSupport.xmlEscape(uri)}\" alt=\"\"/>")
            } else {
                val (start, end) = AvatarPalette.colorsFor(conversation.talker)
                val initial = ExportSupport.xmlEscape(AvatarPalette.initial(conversation.displayName, conversation.isGroup))
                append("<span class=\"av\" style=\"background:linear-gradient(135deg,${AvatarPalette.hex(start)},${AvatarPalette.hex(end)})\">")
                append(initial)
                append("</span>")
            }
            append("<span class=\"txt\"><span class=\"nm\">")
            append(ExportSupport.xmlEscape(conversation.displayName))
            append("</span><span class=\"mt\">")
            append("${Formatters.formatCount(conversation.messageCount)} 条消息 · ${if (conversation.isGroup) "群聊" else "单聊"}")
            append("</span></span><span class=\"ck\">✓</span></button>\n")
        }
        append("</div>")
    }

    // ---------------------------------------------------------------- 内容块

    private data class SvgBlock(
        val height: Int,
        val cssClass: String,
        val convIndex: Int,
        val search: String?,
        val inner: String,
    )

    private fun writeBlock(writer: BufferedWriter, block: SvgBlock, y: Int) {
        writer.write("<g class=\"blk ${block.cssClass}\" data-h=\"${block.height}\" data-conv=\"${block.convIndex}\"")
        if (block.search != null) {
            writer.write(" data-search=\"")
            writer.write(ExportSupport.xmlEscape(block.search))
            writer.write("\"")
        }
        writer.write(" transform=\"translate(0,$y)\">\n")
        writer.write(block.inner)
        writer.write("</g>\n")
    }

    private suspend fun buildConversationHeader(
        convIndex: Int,
        conversation: ExportConversation,
        avatars: AvatarStore,
        state: SvgState,
        measurer: SvgTextMeasurer,
    ): SvgBlock {
        val inner = StringBuilder()
        inner.append("<rect x=\"$MARGIN\" y=\"0\" width=\"$CONTENT_WIDTH\" height=\"96\" rx=\"24\" fill=\"#FFFFFF\" stroke=\"$LINE_COLOR\" stroke-width=\"1.5\"/>\n")
        val uri = avatars.uri(conversation.talker)
        appendAvatar(
            sb = inner,
            state = state,
            x = MARGIN + 18f,
            y = 16f,
            size = 64,
            radius = 18,
            uri = uri,
            seed = conversation.talker,
            initial = AvatarPalette.initial(conversation.displayName, conversation.isGroup),
            initialFont = 26,
        )
        val pillLabel = if (conversation.isGroup) "群聊" else "单聊"
        val pillWidth = 62
        val pillLeft = PAGE_WIDTH - MARGIN - 18 - pillWidth
        val nameMax = pillLeft - 12 - (MARGIN + 18 + 64 + 16)
        val name = measurer.fit(conversation.displayName, 27f, nameMax.toFloat())
        inner.append("<text x=\"${MARGIN + 18 + 64 + 16}\" y=\"44\" font-size=\"27\" font-weight=\"700\" fill=\"$TEXT_COLOR\">")
        inner.append(ExportSupport.xmlEscape(name))
        inner.append("</text>\n")
        inner.append("<text x=\"${MARGIN + 18 + 64 + 16}\" y=\"74\" font-size=\"18\" fill=\"$MUTED_COLOR\">")
        inner.append("${Formatters.formatCount(conversation.messageCount)} 条消息 · ${if (conversation.isGroup) "群聊" else "单聊"}")
        inner.append("</text>\n")
        inner.append("<rect x=\"$pillLeft\" y=\"33\" width=\"$pillWidth\" height=\"30\" rx=\"15\" fill=\"$CHIP_COLOR\"/>\n")
        inner.append("<text x=\"${pillLeft + pillWidth / 2}\" y=\"53\" text-anchor=\"middle\" font-size=\"15\" font-weight=\"600\" fill=\"#0F6B57\">$pillLabel</text>\n")
        return SvgBlock(height = 96 + 20, cssClass = "conv-head", convIndex = convIndex, search = null, inner = inner.toString())
    }

    private fun buildDayBlock(convIndex: Int, label: String, measurer: SvgTextMeasurer): SvgBlock {
        val textWidth = measurer.measure(label, 18f)
        val pillWidth = textWidth + 36f
        val inner = buildString {
            append("<rect x=\"${fmt(PAGE_WIDTH / 2f - pillWidth / 2f)}\" y=\"12\" width=\"${fmt(pillWidth)}\" height=\"38\" rx=\"19\" fill=\"$CHIP_COLOR\"/>\n")
            append("<text x=\"${PAGE_WIDTH / 2f}\" y=\"38\" text-anchor=\"middle\" font-size=\"18\" fill=\"$MUTED_COLOR\">")
            append(ExportSupport.xmlEscape(label))
            append("</text>\n")
        }
        return SvgBlock(height = 66, cssClass = "day", convIndex = convIndex, search = null, inner = inner)
    }

    private suspend fun buildMessageBlock(
        convIndex: Int,
        message: ChatMessage,
        isGroup: Boolean,
        avatars: AvatarStore,
        mediaStore: ExportMediaStore,
        catalog: EmojiCatalog?,
        state: SvgState,
        measurer: SvgTextMeasurer,
    ): SvgBlock {
        val search = (message.senderName + " " + message.text).lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        if (message.kind == MessageKind.SYSTEM) {
            val label = message.text.replace("\u0000", "").ifBlank { "系统消息" }
            val maxTextWidth = CONTENT_WIDTH - 48f
            val lines = wrapPlainLines(label, 18f, maxTextWidth, measurer)
            var maxLine = 0f
            for (line in lines) maxLine = max(maxLine, measurer.measure(line, 18f))
            val pillWidth = (maxLine + 40f).coerceAtMost(CONTENT_WIDTH.toFloat())
            val pillHeight = 14f + lines.size * 26f + 8f
            val inner = buildString {
                append("<rect x=\"${fmt(PAGE_WIDTH / 2f - pillWidth / 2f)}\" y=\"12\" width=\"${fmt(pillWidth)}\" height=\"${fmt(pillHeight)}\" rx=\"19\" fill=\"$CHIP_COLOR\"/>\n")
                lines.forEachIndexed { index, line ->
                    append("<text x=\"${PAGE_WIDTH / 2f}\" y=\"${fmt(12f + 14f + 18f + index * 26f)}\" text-anchor=\"middle\" font-size=\"18\" fill=\"$MUTED_COLOR\">")
                    append(ExportSupport.xmlEscape(line))
                    append("</text>\n")
                }
            }
            return SvgBlock(height = (pillHeight + 24f).toInt(), cssClass = "sys", convIndex = convIndex, search = search, inner = inner)
        }

        val own = message.isSend
        val username = avatars.usernameFor(message.talker, isGroup, own, message.senderId)
        val avatarUri = avatars.uri(username)
        val seed = username ?: message.talker
        val initial = AvatarPalette.initial(if (own) "我" else message.senderName, false)
        val clock = Formatters.formatClock(message.timestamp)
        val metaText = if (isGroup && !own) "${message.senderName} · $clock" else clock

        val avatarX = if (own) (CONTENT_LEFT + CONTENT_WIDTH - AVATAR_SIZE).toFloat() else CONTENT_LEFT.toFloat()
        val bodyLeft = if (own) CONTENT_LEFT.toFloat() else (CONTENT_LEFT + AVATAR_SIZE + AVATAR_GAP).toFloat()
        val bodyRight = if (own) (CONTENT_LEFT + CONTENT_WIDTH - AVATAR_SIZE - AVATAR_GAP).toFloat() else (CONTENT_LEFT + CONTENT_WIDTH).toFloat()

        val media = when (message.kind) {
            MessageKind.IMAGE -> mediaStore.imageUri(message.image?.hash)?.let { uri ->
                val img = message.image
                val ratio = if (img != null && img.width > 0 && img.height > 0) {
                    img.height.toFloat() / img.width
                } else {
                    0.75f
                }
                val w = 300f
                val h = (w * ratio).coerceIn(110f, 420f)
                EmbeddedMedia(uri, w, h, overlay = null, bubble = true)
            }
            MessageKind.VIDEO -> {
                val fileName = message.video?.fileName
                val cover = mediaStore.videoUri(fileName)
                val videoUrl = mediaStore.uploadVideoFile(fileName)
                if (cover != null || videoUrl != null) {
                    val seconds = message.video?.durationSeconds ?: 0
                    val label = if (seconds > 0) "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}" else null
                    EmbeddedMedia(cover.orEmpty(), 300f, 169f, overlay = "video", duration = label, bubble = true, videoUrl = videoUrl)
                } else {
                    null
                }
            }
            MessageKind.STICKER -> mediaStore.stickerUri(message.sticker?.md5, message.sticker?.remoteUrls.orEmpty())?.let { uri ->
                val sw = message.sticker?.width ?: 0
                val sh = message.sticker?.height ?: 0
                val scale = if (sw > 0 && sh > 0) 150f / max(sw, sh) else 1f
                val w = if (sw > 0 && sh > 0) (sw * scale).coerceIn(72f, 150f) else 150f
                val h = if (sw > 0 && sh > 0) (sh * scale).coerceIn(72f, 150f) else 150f
                EmbeddedMedia(uri, w, h, overlay = null, bubble = false)
            }
            else -> null
        }

        val inner = StringBuilder()
        appendAvatar(inner, state, avatarX, 0f, AVATAR_SIZE, AVATAR_RADIUS, avatarUri, seed, initial, 21)

        // 发送者 / 时间
        val metaFont = 18f
        val metaWidth = measurer.measure(metaText, metaFont)
        val metaX = if (own) bodyRight - metaWidth else bodyLeft
        inner.append("<text x=\"${fmt(metaX)}\" y=\"22\" font-size=\"18\" fill=\"$MUTED_COLOR\">")
        inner.append(ExportSupport.xmlEscape(metaText))
        inner.append("</text>\n")

        val contentTop = META_HEIGHT.toFloat()
        val height: Int
        if (message.kind == MessageKind.VOICE) {
            val fileName = message.voice?.fileName
            val voiceUri = mediaStore.voiceUri(fileName)
            val seconds = message.voice?.durationSeconds ?: 0
            val bubbleWidth = 300f
            val bubbleHeight = 54f
            val bubbleLeft = if (own) bodyRight - bubbleWidth else bodyLeft
            inner.append(
                "<rect x=\"${fmt(bubbleLeft)}\" y=\"${fmt(contentTop)}\" width=\"${fmt(bubbleWidth)}\" height=\"${fmt(bubbleHeight)}\" " +
                    "rx=\"20\" fill=\"#FFFFFF\" stroke=\"$LINE_COLOR\" stroke-width=\"1.5\"/>\n",
            )
            if (voiceUri != null) {
                inner.append(
                    "<foreignObject x=\"${fmt(bubbleLeft + 12)}\" y=\"${fmt(contentTop + 7)}\" " +
                        "width=\"${fmt(bubbleWidth - 24)}\" height=\"40\">\n",
                )
                inner.append("<div xmlns=\"http://www.w3.org/1999/xhtml\" style=\"width:100%;height:100%;margin:0;padding:0;display:flex;align-items:center;\">")
                inner.append(
                    "<audio xmlns=\"http://www.w3.org/1999/xhtml\" controls=\"controls\" preload=\"metadata\" src=\"" +
                        ExportSupport.xmlEscape(voiceUri) + "\" style=\"width:100%;height:38px;display:block;\"></audio>",
                )
                inner.append("</div>\n</foreignObject>\n")
            } else {
                val label = if (seconds > 0) "语音 ${seconds}″" else "语音"
                inner.append("<text x=\"${fmt(bubbleLeft + 20)}\" y=\"${fmt(contentTop + 34)}\" font-size=\"22\" fill=\"$MUTED_COLOR\">")
                inner.append(ExportSupport.xmlEscape("$label · 未配置媒体服务器"))
                inner.append("</text>\n")
            }
            height = max(AVATAR_SIZE.toFloat(), contentTop + bubbleHeight).toInt() + MESSAGE_GAP
            return SvgBlock(
                height = height,
                cssClass = "msg " + if (own) "me" else "other",
                convIndex = convIndex,
                search = search,
                inner = inner.toString(),
            )
        }
        val fileApp = message.app
        if ((message.kind == MessageKind.APP || message.kind == MessageKind.FILE) && fileApp?.isFile == true) {
            val app = fileApp
            val title = app.title.trim().ifBlank { "未命名文件" }
            val fileUri = mediaStore.fileUri(title)
            val ext = app.fileExt.trim().uppercase(Locale.ROOT)
                .ifBlank { title.substringAfterLast('.', "").uppercase(Locale.ROOT) }
            val sizeText = if (app.totalLen > 0) Formatters.formatBytes(app.totalLen) else ""
            val metaLine = listOf(ext, sizeText).filter { it.isNotBlank() }.joinToString(" · ")
            val bubbleWidth = 360f
            val titleFont = 24f
            val titleTop = contentTop + 16f
            val titleLines = wrapPlainLines(title, titleFont, bubbleWidth - 40f, measurer)
            val titleH = titleLines.size * 30f
            val metaH = if (metaLine.isNotEmpty()) 22f else 0f
            val btnTop = titleTop + titleH + metaH + 6f
            val hasButton = fileUri != null
            val bubbleHeight = (titleTop + titleH + metaH + (if (hasButton) 6f + 28f else 0f) + 14f) - contentTop
            val bubbleLeft = if (own) bodyRight - bubbleWidth else bodyLeft
            inner.append(
                "<rect x=\"${fmt(bubbleLeft)}\" y=\"${fmt(contentTop)}\" width=\"${fmt(bubbleWidth)}\" height=\"${fmt(bubbleHeight)}\" " +
                    "rx=\"20\" fill=\"#FFFFFF\" stroke=\"$LINE_COLOR\" stroke-width=\"1.5\"/>\n",
            )
            titleLines.forEachIndexed { index, line ->
                inner.append("<text x=\"${fmt(bubbleLeft + 20)}\" y=\"${fmt(titleTop + 22f + index * 30f)}\" font-size=\"${titleFont.toInt()}\" font-weight=\"600\" fill=\"$TEXT_COLOR\">")
                inner.append(ExportSupport.xmlEscape(line))
                inner.append("</text>\n")
            }
            if (metaLine.isNotEmpty()) {
                inner.append("<text x=\"${fmt(bubbleLeft + 20)}\" y=\"${fmt(titleTop + titleH + 17f)}\" font-size=\"17\" fill=\"$MUTED_COLOR\">")
                inner.append(ExportSupport.xmlEscape(metaLine))
                inner.append("</text>\n")
            }
            if (fileUri != null && !fileUri.startsWith("data:")) {
                val link = ExportSupport.xmlEscape(fileUri)
                val btnY = btnTop
                inner.append("<a href=\"$link\" target=\"_blank\" rel=\"noopener\">")
                inner.append("<rect x=\"${fmt(bubbleLeft + 20)}\" y=\"${fmt(btnY)}\" width=\"116\" height=\"24\" rx=\"8\" fill=\"#0F6B57\"/>")
                inner.append("<text x=\"${fmt(bubbleLeft + 78)}\" y=\"${fmt(btnY + 17)}\" text-anchor=\"middle\" font-size=\"14\" font-weight=\"600\" fill=\"#FFFFFF\">打开 / 预览</text></a>\n")
                inner.append("<a href=\"$link?download=1\" target=\"_blank\" rel=\"noopener\">")
                inner.append("<rect x=\"${fmt(bubbleLeft + 146)}\" y=\"${fmt(btnY)}\" width=\"64\" height=\"24\" rx=\"8\" fill=\"#EEF2EC\"/>")
                inner.append("<text x=\"${fmt(bubbleLeft + 178)}\" y=\"${fmt(btnY + 17)}\" text-anchor=\"middle\" font-size=\"14\" font-weight=\"600\" fill=\"#0F6B57\">下载</text></a>\n")
            } else if (fileUri != null) {
                inner.append("<foreignObject x=\"${fmt(bubbleLeft + 20)}\" y=\"${fmt(btnTop - 2f)}\" width=\"124\" height=\"28\">\n")
                inner.append("<div xmlns=\"http://www.w3.org/1999/xhtml\" style=\"width:100%;height:100%;margin:0;padding:0;\">")
                inner.append("<a xmlns=\"http://www.w3.org/1999/xhtml\" href=\"").append(ExportSupport.xmlEscape(fileUri))
                    .append("\" download=\"").append(ExportSupport.xmlEscape(title))
                    .append("\" style=\"display:inline-block;padding:4px 12px;border-radius:8px;background:#0F6B57;color:#FFFFFF;font-size:14px;font-weight:600;text-decoration:none;line-height:20px;\">保存文件</a>")
                inner.append("</div>\n</foreignObject>\n")
                inner.append("<text x=\"${fmt(bubbleLeft + 154)}\" y=\"${fmt(btnTop + 17f)}\" font-size=\"13\" fill=\"$MUTED_COLOR\">文件较小，已内嵌</text>\n")
            } else {
                inner.append("<text x=\"${fmt(bubbleLeft + 20)}\" y=\"${fmt(btnTop + 14f)}\" font-size=\"14\" fill=\"$MUTED_COLOR\">")
                inner.append("未找到本机文件或未配置媒体服务器")
                inner.append("</text>\n")
            }
            height = max(AVATAR_SIZE.toFloat(), contentTop + bubbleHeight).toInt() + MESSAGE_GAP
            return SvgBlock(
                height = height,
                cssClass = "msg " + if (own) "me" else "other",
                convIndex = convIndex,
                search = search,
                inner = inner.toString(),
            )
        }
        if ((message.kind == MessageKind.APP || message.kind == MessageKind.LINK) && message.app != null) {
            val app = message.app
            val quoteLine = app.quote?.let { q ->
                val who = q.senderName.trim()
                val snippet = q.snippet.trim()
                when {
                    who.isNotEmpty() && snippet.isNotEmpty() -> "$who: $snippet"
                    who.isNotEmpty() -> who
                    else -> snippet
                }
            }?.takeIf { it.isNotEmpty() }
            if (app.title.isNotBlank() || app.description.isNotBlank() || quoteLine != null) {
                val thumbUri = app.thumbHash?.trim()?.takeIf { it.isNotEmpty() }?.let { mediaStore.imageUri(it) }
                val footer = listOf(app.label, app.source.trim()).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                val hasThumb = thumbUri != null
                val cardPad = 16f
                val thumbSize = 64f
                val thumbExtra = if (hasThumb) thumbSize + 12f else 0f
                val maxText = 420f - cardPad * 2 - thumbExtra
                val titleFont = 23f
                val bodyFont = 19f
                val quoteFont = 18f
                val footerFont = 16f
                var desired = 0f
                if (app.title.isNotBlank()) desired = max(desired, measurer.measure(app.title.trim(), titleFont))
                if (app.description.isNotBlank()) desired = max(desired, measurer.measure(app.description.trim(), bodyFont))
                if (footer.isNotEmpty()) desired = max(desired, measurer.measure(footer, footerFont))
                if (quoteLine != null) desired = max(desired, measurer.measure(quoteLine, quoteFont) + 20f)
                desired = desired.coerceIn(160f, maxText)
                val cardWidth = desired + cardPad * 2 + thumbExtra
                val titleLines = if (app.title.isNotBlank()) wrapPlainLines(app.title.trim(), titleFont, desired, measurer) else emptyList()
                val bodyLines = if (app.description.isNotBlank()) wrapPlainLines(app.description.trim(), bodyFont, desired, measurer) else emptyList()
                val quoteLines = if (quoteLine != null) wrapPlainLines(quoteLine, quoteFont, desired - 20f, measurer) else emptyList()
                val titleH = titleLines.size * 30f
                val bodyH = bodyLines.size * 28f
                val quoteH = if (quoteLines.isNotEmpty()) quoteLines.size * 26f + 14f else 0f
                val footerH = if (footer.isNotEmpty()) 22f else 0f
                var contentH = 0f
                if (quoteH > 0f) contentH += quoteH
                if (titleH > 0f) {
                    if (contentH > 0f) contentH += 6f
                    contentH += titleH
                }
                if (bodyH > 0f) {
                    if (contentH > 0f) contentH += 6f
                    contentH += bodyH
                }
                if (footerH > 0f) {
                    if (contentH > 0f) contentH += 6f
                    contentH += footerH
                }
                contentH = max(contentH, if (hasThumb) thumbSize else 0f)
                val cardHeight = contentH + cardPad * 2
                val cardLeft = if (own) bodyRight - cardWidth else bodyLeft
                val textLeft = cardLeft + cardPad
                val startY = contentTop + cardPad
                inner.append("<rect x=\"${fmt(cardLeft)}\" y=\"${fmt(contentTop)}\" width=\"${fmt(cardWidth)}\" height=\"${fmt(cardHeight)}\" rx=\"18\" fill=\"#FFFFFF\" stroke=\"$LINE_COLOR\" stroke-width=\"1.5\"/>\n")
                var cy = startY
                if (quoteLines.isNotEmpty()) {
                    inner.append("<rect x=\"${fmt(textLeft)}\" y=\"${fmt(cy)}\" width=\"${fmt(desired)}\" height=\"${fmt(quoteH)}\" rx=\"10\" fill=\"$CHIP_COLOR\"/>\n")
                    quoteLines.forEachIndexed { index, line ->
                        inner.append("<text x=\"${fmt(textLeft + 10f)}\" y=\"${fmt(cy + 20f + index * 26f)}\" font-size=\"${quoteFont.toInt()}\" fill=\"#5A6660\">")
                        inner.append(ExportSupport.xmlEscape(line))
                        inner.append("</text>\n")
                    }
                    cy += quoteH
                }
                if (titleLines.isNotEmpty()) {
                    if (cy > startY) cy += 6f
                    titleLines.forEachIndexed { index, line ->
                        inner.append("<text x=\"${fmt(textLeft)}\" y=\"${fmt(cy + 23f + index * 30f)}\" font-size=\"${titleFont.toInt()}\" font-weight=\"700\" fill=\"$TEXT_COLOR\">")
                        inner.append(ExportSupport.xmlEscape(line))
                        inner.append("</text>\n")
                    }
                    cy += titleH
                }
                if (bodyLines.isNotEmpty()) {
                    if (cy > startY) cy += 6f
                    bodyLines.forEachIndexed { index, line ->
                        inner.append("<text x=\"${fmt(textLeft)}\" y=\"${fmt(cy + 20f + index * 28f)}\" font-size=\"${bodyFont.toInt()}\" fill=\"#4E5A54\">")
                        inner.append(ExportSupport.xmlEscape(line))
                        inner.append("</text>\n")
                    }
                    cy += bodyH
                }
                if (footer.isNotEmpty()) {
                    if (cy > startY) cy += 6f
                    inner.append("<text x=\"${fmt(textLeft)}\" y=\"${fmt(cy + 16f)}\" font-size=\"${footerFont.toInt()}\" fill=\"$MUTED_COLOR\">")
                    inner.append(ExportSupport.xmlEscape(footer))
                    inner.append("</text>\n")
                }
                thumbUri?.let { uri ->
                    val clip = clipId(state, 64, 12)
                    val tx = cardLeft + cardWidth - cardPad - thumbSize
                    val ty = contentTop + cardPad
                    inner.append("<g transform=\"translate(${fmt(tx)},${fmt(ty)})\" clip-path=\"url(#$clip)\">")
                    inner.append("<image width=\"${thumbSize.toInt()}\" height=\"${thumbSize.toInt()}\" preserveAspectRatio=\"xMidYMid slice\" href=\"${ExportSupport.xmlEscape(uri)}\"/>")
                    inner.append("</g>\n")
                }
                height = max(AVATAR_SIZE.toFloat(), contentTop + cardHeight).toInt() + MESSAGE_GAP
                return SvgBlock(
                    height = height,
                    cssClass = "msg " + if (own) "me" else "other",
                    convIndex = convIndex,
                    search = search,
                    inner = inner.toString(),
                )
            }
        }
        if (media != null) {
            val bubbleLeft = if (own) bodyRight - media.width else bodyLeft
            if (media.bubble) {
                inner.append(
                    "<rect x=\"${fmt(bubbleLeft)}\" y=\"${fmt(contentTop)}\" width=\"${fmt(media.width)}\" height=\"${fmt(media.height)}\" " +
                        "rx=\"20\" fill=\"#FFFFFF\" stroke=\"$LINE_COLOR\" stroke-width=\"1.5\"/>\n",
                )
            }
            val clip = if (media.bubble) imageClipId(state, media.width, media.height) else null
            val videoUrl = media.videoUrl
            if (media.overlay == "video" && videoUrl != null) {
                if (clip != null) {
                    inner.append("<g clip-path=\"url(#$clip)\">\n")
                }
                inner.append(
                    "<foreignObject x=\"${fmt(bubbleLeft)}\" y=\"${fmt(contentTop)}\" " +
                        "width=\"${fmt(media.width)}\" height=\"${fmt(media.height)}\">\n",
                )
                inner.append("<div xmlns=\"http://www.w3.org/1999/xhtml\" style=\"width:100%;height:100%;margin:0;padding:0;\">")
                inner.append(
                    "<video xmlns=\"http://www.w3.org/1999/xhtml\" controls=\"controls\" preload=\"metadata\" " +
                        "playsinline=\"playsinline\"",
                )
                if (media.uri.isNotEmpty()) {
                    inner.append(" poster=\"").append(ExportSupport.xmlEscape(media.uri)).append("\"")
                }
                inner.append(" src=\"").append(ExportSupport.xmlEscape(videoUrl))
                    .append("\" style=\"width:100%;height:100%;object-fit:cover;border-radius:20px;background:#000;display:block;\"></video>")
                inner.append("</div>\n</foreignObject>\n")
                if (clip != null) inner.append("</g>\n")
            } else {
                if (clip != null) {
                    inner.append("<g clip-path=\"url(#$clip)\">\n")
                }
                if (media.uri.isNotEmpty()) {
                    inner.append(
                        "<image x=\"${fmt(bubbleLeft)}\" y=\"${fmt(contentTop)}\" width=\"${fmt(media.width)}\" height=\"${fmt(media.height)}\" " +
                            "preserveAspectRatio=\"xMidYMid slice\" href=\"${ExportSupport.xmlEscape(media.uri)}\"/>\n",
                    )
                }
                if (clip != null) inner.append("</g>\n")
            }
            if (media.overlay == "video") {
                if (videoUrl == null) {
                    val cx = bubbleLeft + media.width / 2f
                    val cy = contentTop + media.height / 2f
                    inner.append("<circle cx=\"${fmt(cx)}\" cy=\"${fmt(cy)}\" r=\"28\" fill=\"#000000\" fill-opacity=\"0.42\"/>\n")
                    inner.append(
                        "<path d=\"M${fmt(cx - 8)} ${fmt(cy - 12)} L${fmt(cx + 14)} ${fmt(cy)} L${fmt(cx - 8)} ${fmt(cy + 12)} Z\" fill=\"#FFFFFF\"/>\n",
                    )
                }
                if (media.duration != null) {
                    inner.append(
                        "<rect x=\"${fmt(bubbleLeft + media.width - 62)}\" y=\"${fmt(contentTop + media.height - 32)}\" width=\"52\" height=\"24\" rx=\"12\" fill=\"#000000\" fill-opacity=\"0.5\"/>\n",
                    )
                    inner.append(
                        "<text x=\"${fmt(bubbleLeft + media.width - 36)}\" y=\"${fmt(contentTop + media.height - 15)}\" text-anchor=\"middle\" font-size=\"14\" fill=\"#FFFFFF\">${media.duration}</text>\n",
                    )
                }
            }
            height = max(AVATAR_SIZE.toFloat(), contentTop + media.height).toInt() + MESSAGE_GAP
        } else {
            val rawText = ExportSupport.cleanXmlText(message.text.replace("\u0000", "")).ifBlank { " " }
            val lines = layoutText(rawText, mediaStore, catalog, measurer)
            var maxLine = 0f
            for (line in lines) {
                var lineWidth = 0f
                for (token in line) lineWidth += token.width
                maxLine = max(maxLine, lineWidth)
            }
            val bubbleWidth = (ceil(maxLine).toInt() + BUBBLE_PAD_X * 2).coerceAtLeast(MIN_BUBBLE_WIDTH)
            val bubbleHeight = lines.size * LINE_HEIGHT + BUBBLE_PAD_Y * 2
            val bubbleLeft = if (own) bodyRight - bubbleWidth else bodyLeft
            if (own) {
                inner.append(
                    "<rect x=\"${fmt(bubbleLeft)}\" y=\"${fmt(contentTop)}\" width=\"$bubbleWidth\" height=\"$bubbleHeight\" " +
                        "rx=\"20\" fill=\"url(#meGrad)\"/>\n",
                )
            } else {
                inner.append(
                    "<rect x=\"${fmt(bubbleLeft)}\" y=\"${fmt(contentTop)}\" width=\"$bubbleWidth\" height=\"$bubbleHeight\" " +
                        "rx=\"20\" fill=\"#FFFFFF\" stroke=\"$LINE_COLOR\" stroke-width=\"1.5\"/>\n",
                )
            }
            val textFill = if (own) "#FFFFFF" else TEXT_COLOR
            lines.forEachIndexed { lineIndex, line ->
                val lineTop = contentTop + BUBBLE_PAD_Y + lineIndex * LINE_HEIGHT
                val baseline = lineTop + LINE_BASELINE
                var x = bubbleLeft + BUBBLE_PAD_X
                for (token in line) {
                    when (token) {
                        is InlineToken.Text -> {
                            if (token.text.isNotEmpty()) {
                                inner.append("<text x=\"${fmt(x)}\" y=\"${fmt(baseline)}\" font-size=\"${MSG_FONT.toInt()}\" fill=\"$textFill\" xml:space=\"preserve\">")
                                inner.append(ExportSupport.xmlEscape(token.text))
                                inner.append("</text>\n")
                            }
                            x += token.width
                        }
                        is InlineToken.Emoji -> {
                            val symbol = emojiSymbol(state, token.uri)
                            val ey = lineTop + (LINE_HEIGHT - EMOJI_SIZE) / 2f
                            inner.append(
                                "<use href=\"#$symbol\" xlink:href=\"#$symbol\" x=\"${fmt(x)}\" y=\"${fmt(ey)}\" " +
                                    "width=\"${EMOJI_SIZE.toInt()}\" height=\"${EMOJI_SIZE.toInt()}\"/>\n",
                            )
                            x += token.width
                        }
                        InlineToken.Break -> Unit
                    }
                }
            }
            height = max(AVATAR_SIZE.toFloat(), contentTop + bubbleHeight).toInt() + MESSAGE_GAP
        }

        return SvgBlock(
            height = height,
            cssClass = "msg " + if (own) "me" else "other",
            convIndex = convIndex,
            search = search,
            inner = inner.toString(),
        )
    }

    private data class EmbeddedMedia(
        val uri: String,
        val width: Float,
        val height: Float,
        val overlay: String?,
        val duration: String? = null,
        val bubble: Boolean = true,
        val videoUrl: String? = null,
    )

    // ---------------------------------------------------------------- 头像与符号

    private fun appendAvatar(
        sb: StringBuilder,
        state: SvgState,
        x: Float,
        y: Float,
        size: Int,
        radius: Int,
        uri: String?,
        seed: String,
        initial: String,
        initialFont: Int,
    ) {
        val symbol = uri?.let { avatarSymbol(state, it) }
        if (symbol != null) {
            val clip = clipId(state, size, radius)
            sb.append("<g transform=\"translate(${fmt(x)},${fmt(y)})\" clip-path=\"url(#$clip)\">")
            sb.append("<use href=\"#$symbol\" xlink:href=\"#$symbol\" width=\"$size\" height=\"$size\"/>")
            sb.append("</g>\n")
        } else {
            val gradient = gradientId(state, seed)
            sb.append("<g transform=\"translate(${fmt(x)},${fmt(y)})\">")
            sb.append("<rect width=\"$size\" height=\"$size\" rx=\"$radius\" fill=\"url(#$gradient)\"/>")
            val baseline = size / 2f + initialFont * 0.36f
            sb.append("<text x=\"${fmt(size / 2f)}\" y=\"${fmt(baseline)}\" text-anchor=\"middle\" font-size=\"$initialFont\" font-weight=\"700\" fill=\"#FFFFFF\">")
            sb.append(ExportSupport.xmlEscape(initial))
            sb.append("</text></g>\n")
        }
    }

    private fun avatarSymbol(state: SvgState, uri: String): String {
        state.avatarSymbols[uri]?.let { return it }
        val id = state.nextId("av")
        state.avatarSymbols[uri] = id
        state.defs.append("<symbol id=\"$id\" viewBox=\"0 0 100 100\" preserveAspectRatio=\"xMidYMid slice\">")
        state.defs.append("<image width=\"100\" height=\"100\" href=\"${ExportSupport.xmlEscape(uri)}\"/></symbol>\n")
        return id
    }

    private fun emojiSymbol(state: SvgState, uri: String): String {
        state.emojiSymbols[uri]?.let { return it }
        val id = state.nextId("em")
        state.emojiSymbols[uri] = id
        state.defs.append("<symbol id=\"$id\" viewBox=\"0 0 100 100\" preserveAspectRatio=\"xMidYMid meet\">")
        state.defs.append("<image width=\"100\" height=\"100\" href=\"${ExportSupport.xmlEscape(uri)}\"/></symbol>\n")
        return id
    }

    private fun clipId(state: SvgState, size: Int, radius: Int): String {
        val key = "${size}x$radius"
        state.clipIds[key]?.let { return it }
        val id = state.nextId("cp")
        state.clipIds[key] = id
        state.defs.append("<clipPath id=\"$id\"><rect width=\"$size\" height=\"$size\" rx=\"$radius\"/></clipPath>\n")
        return id
    }

    private fun imageClipId(state: SvgState, width: Float, height: Float): String {
        val key = "${width.toInt()}x${height.toInt()}"
        state.clipIds[key]?.let { return it }
        val id = state.nextId("cp")
        state.clipIds[key] = id
        state.defs.append("<clipPath id=\"$id\"><rect width=\"${fmt(width)}\" height=\"${fmt(height)}\" rx=\"20\"/></clipPath>\n")
        return id
    }

    private fun gradientId(state: SvgState, seed: String): String {
        state.gradients[seed]?.let { return it }
        val id = state.nextId("gr")
        state.gradients[seed] = id
        val (start, end) = AvatarPalette.colorsFor(seed)
        state.defs.append(
            "<linearGradient id=\"$id\" x1=\"0\" y1=\"0\" x2=\"1\" y2=\"1\">" +
                "<stop offset=\"0\" stop-color=\"${AvatarPalette.hex(start)}\"/>" +
                "<stop offset=\"1\" stop-color=\"${AvatarPalette.hex(end)}\"/></linearGradient>\n",
        )
        return id
    }

    // ---------------------------------------------------------------- 文本排版

    private sealed interface InlineToken {
        val width: Float

        data class Text(val text: String, override val width: Float) : InlineToken
        data class Emoji(val uri: String, override val width: Float) : InlineToken
        data object Break : InlineToken {
            override val width: Float = 0f
        }
    }

    private suspend fun layoutText(
        text: String,
        mediaStore: ExportMediaStore,
        catalog: EmojiCatalog?,
        measurer: SvgTextMeasurer,
    ): List<List<InlineToken>> {
        val tokens = ArrayList<InlineToken>()
        val segments = if (catalog == null) listOf(EmojiSegment.Text(text)) else catalog.split(text)
        for (segment in segments) {
            when (segment) {
                is EmojiSegment.Text -> tokenizeText(segment.text, measurer, tokens)
                is EmojiSegment.Emoji -> {
                    val uri = mediaStore.emojiUri(segment.ref)
                    if (uri != null) {
                        tokens += InlineToken.Emoji(uri, EMOJI_SIZE + 4f)
                    } else {
                        tokenizeText(segment.token, measurer, tokens)
                    }
                }
            }
        }
        return wrapTokens(tokens, TEXT_MAX_WIDTH.toFloat(), measurer)
    }

    private fun tokenizeText(text: String, measurer: SvgTextMeasurer, out: MutableList<InlineToken>) {
        var index = 0
        val length = text.length
        while (index < length) {
            val ch = text[index]
            when {
                ch == '\r' -> index++
                ch == '\n' -> {
                    out += InlineToken.Break
                    index++
                }
                ch == '\t' || ch == ' ' -> {
                    var end = index + 1
                    while (end < length && (text[end] == ' ' || text[end] == '\t')) end++
                    val run = text.substring(index, end).replace('\t', ' ')
                    out += InlineToken.Text(run, measurer.measure(run, MSG_FONT))
                    index = end
                }
                ch.code in 0x21..0x7E -> {
                    var end = index + 1
                    while (end < length && text[end].code in 0x21..0x7E) end++
                    val word = text.substring(index, end)
                    out += InlineToken.Text(word, measurer.measure(word, MSG_FONT))
                    index = end
                }
                else -> {
                    val codePoint = text.codePointAt(index)
                    val piece = String(Character.toChars(codePoint))
                    out += InlineToken.Text(piece, measurer.measure(piece, MSG_FONT))
                    index += Character.charCount(codePoint)
                }
            }
        }
    }

    private fun wrapTokens(
        tokens: List<InlineToken>,
        maxWidth: Float,
        measurer: SvgTextMeasurer,
    ): List<List<InlineToken>> {
        val lines = ArrayList<MutableList<InlineToken>>()
        var line = ArrayList<InlineToken>()
        var width = 0f
        fun flush() {
            lines += line
            line = ArrayList()
            width = 0f
        }
        fun appendText(value: String, textWidth: Float) {
            line += InlineToken.Text(value, textWidth)
            width += textWidth
        }
        for (token in tokens) {
            when (token) {
                InlineToken.Break -> flush()
                is InlineToken.Text -> {
                    if (token.text.isBlank() && line.isEmpty()) continue
                    if (width + token.width <= maxWidth) {
                        appendText(token.text, token.width)
                        continue
                    }
                    if (line.isNotEmpty()) flush()
                    if (token.text.isBlank()) continue
                    if (token.width <= maxWidth) {
                        appendText(token.text, token.width)
                        continue
                    }
                    // 超长单词按字符拆分
                    var buffer = StringBuilder()
                    var bufferWidth = 0f
                    for (ch in token.text) {
                        val charWidth = measurer.measure(ch.toString(), MSG_FONT)
                        if (width + bufferWidth + charWidth > maxWidth && (buffer.isNotEmpty() || line.isNotEmpty())) {
                            if (buffer.isNotEmpty()) {
                                appendText(buffer.toString(), bufferWidth)
                                buffer = StringBuilder()
                                bufferWidth = 0f
                            }
                            flush()
                        }
                        buffer.append(ch)
                        bufferWidth += charWidth
                    }
                    if (buffer.isNotEmpty()) appendText(buffer.toString(), bufferWidth)
                }
                is InlineToken.Emoji -> {
                    if (width + token.width > maxWidth && line.isNotEmpty()) flush()
                    line += token
                    width += token.width
                }
            }
        }
        if (line.isNotEmpty() || lines.isEmpty()) lines += line
        return lines
    }

    /**
     * 把纯文本按宽度折行（不限制行数、不截断），用于系统消息气泡与卡片文本。
     * 逐字符累加宽度，避免对超长文本反复测量子串。
     */
    private fun wrapPlainLines(
        text: String,
        fontSize: Float,
        maxWidth: Float,
        measurer: SvgTextMeasurer,
    ): List<String> {
        val lines = ArrayList<String>()
        val rawLines = text.replace("\r", "").split('\n')
        for (raw in rawLines) {
            if (raw.isEmpty()) {
                lines += ""
                continue
            }
            var lineStart = 0
            var width = 0f
            var index = 0
            while (index < raw.length) {
                val codePoint = raw.codePointAt(index)
                val piece = String(Character.toChars(codePoint))
                val w = measurer.measure(piece, fontSize)
                if (width + w > maxWidth && index > lineStart) {
                    lines += raw.substring(lineStart, index)
                    lineStart = index
                    width = 0f
                }
                width += w
                index += Character.charCount(codePoint)
            }
            lines += raw.substring(lineStart)
        }
        if (lines.isEmpty()) lines += ""
        return lines
    }

    private class SvgTextMeasurer {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }

        fun measure(text: String, size: Float): Float {
            if (text.isEmpty()) return 0f
            paint.textSize = size
            return paint.measureText(text)
        }

        /** 超出 maxWidth 时截断并追加省略号。 */
        fun fit(text: String, size: Float, maxWidth: Float): String {
            if (measure(text, size) <= maxWidth) return text
            val ellipsis = "…"
            val ellipsisWidth = measure(ellipsis, size)
            var end = text.length
            while (end > 0) {
                val candidate = text.substring(0, end)
                if (measure(candidate, size) + ellipsisWidth <= maxWidth) return candidate + ellipsis
                end--
            }
            return ellipsis
        }
    }

    private class SvgState {
        val defs = StringBuilder()
        val avatarSymbols = HashMap<String, String>()
        val emojiSymbols = HashMap<String, String>()
        val clipIds = HashMap<String, String>()
        val gradients = HashMap<String, String>()
        private var counter = 0

        fun nextId(prefix: String): String = "$prefix${counter++}"
    }

    companion object {
        const val PAGE_WIDTH = 720
        const val MARGIN = 24
        const val CONTENT_LEFT = MARGIN
        const val CONTENT_WIDTH = PAGE_WIDTH - MARGIN * 2
        const val HERO_HEIGHT = 170
        const val TOOLBAR_HEIGHT = 76
        const val TOOLBAR_TOP = HERO_HEIGHT
        const val TOOLBAR_BOTTOM = HERO_HEIGHT + TOOLBAR_HEIGHT
        const val CONTENT_TOP = TOOLBAR_BOTTOM + 18
        const val FOOTER_HEIGHT = 58
        const val BOTTOM_PAD = 18

        const val AVATAR_SIZE = 56
        const val AVATAR_RADIUS = 16
        const val AVATAR_GAP = 14
        const val META_HEIGHT = 34
        const val MSG_FONT = 26f
        const val LINE_HEIGHT = 40f
        const val LINE_BASELINE = 29f
        const val EMOJI_SIZE = 32f
        const val BUBBLE_PAD_X = 18
        const val BUBBLE_PAD_Y = 14
        const val MIN_BUBBLE_WIDTH = 84
        const val MESSAGE_GAP = 18
        const val TEXT_MAX_WIDTH = CONTENT_WIDTH - AVATAR_SIZE - AVATAR_GAP - BUBBLE_PAD_X * 2

        private const val BG_COLOR = "#F5F6F0"
        private const val CHIP_COLOR = "#EEF2EC"
        private const val LINE_COLOR = "#E2E9E3"
        private const val TEXT_COLOR = "#1B2420"
        private const val MUTED_COLOR = "#6E7A73"

        private fun fmt(value: Float): String =
            if (value == value.toInt().toFloat()) value.toInt().toString() else String.format(Locale.US, "%.1f", value)

        private val STATIC_DEFS = """
<linearGradient id="heroGrad" x1="0" y1="0" x2="1" y2="1">
  <stop offset="0" stop-color="#0A473B"/>
  <stop offset="0.55" stop-color="#0F6B57"/>
  <stop offset="1" stop-color="#248A72"/>
</linearGradient>
<linearGradient id="meGrad" x1="0" y1="0" x2="1" y2="1">
  <stop offset="0" stop-color="#0F6B57"/>
  <stop offset="1" stop-color="#1D8A71"/>
</linearGradient>
        """.trimIndent() + "\n"

        private val SVG_STYLE = """
#wt { width: 100%; max-width: 720px; height: auto; display: block; margin: 0 auto; background: #F5F6F0; }
text {
  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", "Noto Sans CJK SC", "Noto Sans SC", sans-serif;
}
#convBtn { cursor: pointer; outline: none; }
#convBtn:focus { outline: none; }
#convBtn:hover rect { stroke: #0F6B57; }
.wt-input {
  width: 100%; height: 100%; box-sizing: border-box; margin: 0;
  border: 1px solid #E2E9E3; border-radius: 14px; background: #FFFFFF; color: #1B2420;
  font-size: 15px; padding: 0 14px; outline: none; font-family: inherit;
  -webkit-appearance: none; appearance: none;
}
.wt-input::placeholder { color: #93A39B; }
.wt-input:focus { border-color: #0F6B57; box-shadow: 0 0 0 3px rgba(15,107,87,0.12); }
.wt-menu {
  height: 100%; box-sizing: border-box; background: #FFFFFF; border: 1px solid #E2E9E3;
  border-radius: 20px; box-shadow: 0 18px 48px rgba(15,60,48,0.22); padding: 8px;
  overflow-y: auto; -webkit-overflow-scrolling: touch;
  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", sans-serif;
}
.wt-item {
  display: flex; align-items: center; gap: 10px; width: 100%; box-sizing: border-box;
  padding: 8px 10px; border: 0; border-radius: 14px; background: transparent;
  text-align: left; font-family: inherit; cursor: pointer; color: #1B2420; margin: 0;
}
.wt-item:focus { outline: none; }
.wt-item:hover { background: #F2F6F3; }
.wt-item.active { background: #E3F1EC; }
.wt-item .av {
  width: 38px; height: 38px; border-radius: 12px; flex: 0 0 38px; object-fit: cover;
  display: inline-flex; align-items: center; justify-content: center;
  color: #FFFFFF; font-weight: 700; font-size: 15px;
}
.wt-item .txt { flex: 1 1 auto; min-width: 0; display: flex; flex-direction: column; }
.wt-item .nm { font-size: 14px; font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.wt-item .mt { font-size: 11px; color: #6E7A73; margin-top: 1px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.wt-item .ck { font-size: 15px; color: #0F6B57; opacity: 0; font-weight: 700; flex: 0 0 auto; }
.wt-item.active .ck { opacity: 1; }
        """.trimIndent()

        private val SVG_SCRIPT = """
(function () {
  var svg = document.getElementById('wt');
  var q = document.getElementById('q');
  var btn = document.getElementById('convBtn');
  var label = document.getElementById('convLabel');
  var menuWrap = document.getElementById('menuWrap');
  var menu = document.getElementById('menu');
  var count = document.getElementById('count');
  var empty = document.getElementById('empty');
  var footer = document.getElementById('footer');
  var bg = document.getElementById('bg');
  var blocks = Array.prototype.slice.call(document.querySelectorAll('#content .blk'));
  var items = Array.prototype.slice.call(document.querySelectorAll('.wt-item'));
  var CONTENT_TOP = $CONTENT_TOP;
  var FOOTER_H = $FOOTER_HEIGHT;
  var BOTTOM_PAD = $BOTTOM_PAD;
  var state = { conv: -1 };

  function currentTerm() {
    return q && q.value ? q.value.trim().toLowerCase() : '';
  }

  function apply() {
    var term = currentTerm();
    var conv = state.conv;
    var matched = {};
    if (term) {
      blocks.forEach(function (b) {
        var cls = b.getAttribute('class') || '';
        if (cls.indexOf('msg') !== -1 || cls.indexOf('sys') !== -1) {
          var s = b.getAttribute('data-search') || '';
          if (s.indexOf(term) !== -1) matched[b.getAttribute('data-conv')] = true;
        }
      });
    }
    var y = CONTENT_TOP;
    var shown = 0;
    blocks.forEach(function (b) {
      var c = b.getAttribute('data-conv');
      var h = parseFloat(b.getAttribute('data-h')) || 0;
      var cls = b.getAttribute('class') || '';
      var ok = (conv < 0 || c === String(conv));
      if (ok && term) {
        if (cls.indexOf('day') !== -1) ok = false;
        else if (cls.indexOf('conv-head') !== -1) ok = !!matched[c];
        else ok = (b.getAttribute('data-search') || '').indexOf(term) !== -1;
      }
      if (ok) {
        b.removeAttribute('display');
        b.setAttribute('transform', 'translate(0,' + y + ')');
        y += h;
        if (cls.indexOf('msg') !== -1 || cls.indexOf('sys') !== -1) shown++;
      } else {
        b.setAttribute('display', 'none');
      }
    });
    var filtering = term.length > 0 || conv >= 0;
    if (shown === 0) {
      empty.removeAttribute('display');
      empty.setAttribute('transform', 'translate(0,' + y + ')');
      y += 72;
    } else {
      empty.setAttribute('display', 'none');
    }
    footer.setAttribute('transform', 'translate(0,' + y + ')');
    var total = y + FOOTER_H + BOTTOM_PAD;
    svg.setAttribute('height', total);
    svg.setAttribute('viewBox', '0 0 720 ' + total);
    bg.setAttribute('height', total);
    if (count) count.textContent = (filtering ? '匹配 ' : '共 ') + shown.toLocaleString('zh-CN') + ' 条';
  }

  function closeMenu() {
    if (menuWrap) menuWrap.setAttribute('display', 'none');
    if (btn) btn.setAttribute('aria-expanded', 'false');
  }

  function openMenu() {
    if (!menuWrap) return;
    menuWrap.removeAttribute('display');
    if (menu) {
      var h = Math.min(420, Math.max(64, menu.scrollHeight + 2));
      menuWrap.setAttribute('height', h);
    }
    if (btn) btn.setAttribute('aria-expanded', 'true');
    try {
      var rect = menuWrap.getBoundingClientRect();
      if (rect.bottom > window.innerHeight) window.scrollBy(0, rect.bottom - window.innerHeight + 12);
    } catch (e) {}
  }

  function select(conv) {
    state.conv = conv;
    var name = '全部会话';
    items.forEach(function (it) {
      var v = parseInt(it.getAttribute('data-conv'), 10);
      if (v === conv) {
        it.classList.add('active');
        name = it.getAttribute('data-name') || name;
      } else {
        it.classList.remove('active');
      }
    });
    if (label) label.textContent = name.length > 9 ? name.slice(0, 9) + '…' : name;
    closeMenu();
    apply();
    try { window.scrollTo(0, 0); } catch (e) {}
  }

  if (btn) {
    btn.addEventListener('click', function (e) {
      e.stopPropagation();
      if (menuWrap && menuWrap.getAttribute('display') === 'none') openMenu(); else closeMenu();
    });
  }
  if (menu) {
    menu.addEventListener('click', function (e) { e.stopPropagation(); });
  }
  items.forEach(function (it) {
    it.addEventListener('click', function (e) {
      e.stopPropagation();
      select(parseInt(it.getAttribute('data-conv'), 10));
    });
  });
  document.addEventListener('click', function () { closeMenu(); });
  if (q) q.addEventListener('input', apply);
  apply();
})();
        """.trimIndent()
    }
}
