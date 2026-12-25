package com.wetrace.app.data.export

import com.wetrace.app.data.db.ChatDatabase
import com.wetrace.app.data.media.EmojiCatalog
import com.wetrace.app.data.media.EmojiRef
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
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.time.LocalDate
import java.util.Locale

/**
 * 生成单文件、内置搜索的响应式 HTML 聊天归档。
 * - 会话与消息头像、内置表情、图片 / 视频封面 / 表情包缩略图默认以 data URI 内嵌（CSS 类去重）；
 * - 配置了媒体服务器时改用远程 URL（同一资源只上传一次），上传失败自动回退内嵌；
 * - 工具栏提供自定义会话切换面板（含头像、消息数、选中态）与关键词搜索；
 * - 所有媒体字节都通过 MediaRepository 只读获取，不修改微信目录。
 */
class HtmlExporter(
    private val mediaRepository: MediaRepository? = null,
    private val remote: RemoteMediaUploader? = null,
) : ChatExporter {

    private class RenderContext(
        val avatars: AvatarStore,
        val mediaStore: ExportMediaStore,
        val catalog: EmojiCatalog?,
    ) {
        val extraCss = StringBuilder()
        private val avatarClasses = HashMap<String, String?>()
        private val emojiClasses = HashMap<String, String?>()

        /** 取得（或懒生成）某个用户名的头像 CSS 类；头像缺失时返回 null，由调用方回退渐变首字头像。 */
        suspend fun avatarClass(username: String?): String? {
            val name = username?.trim().orEmpty()
            if (name.isEmpty()) return null
            if (avatarClasses.containsKey(name)) return avatarClasses[name]
            val uri = avatars.uri(name)
            if (uri == null) {
                avatarClasses[name] = null
                return null
            }
            val cls = "av${avatarClasses.size}"
            avatarClasses[name] = cls
            extraCss.append(".$cls{background-image:url(\"$uri\")}\n")
            return cls
        }

        /** 内置表情的 CSS 类（同一表情只内嵌一份 data URI 或只引用一个远程地址）。 */
        suspend fun emojiClass(ref: EmojiRef): String? {
            if (emojiClasses.containsKey(ref.key)) return emojiClasses[ref.key]
            val uri = mediaStore.emojiUri(ref)
            val cls = if (uri == null) {
                null
            } else {
                "em${emojiClasses.size}".also { extraCss.append(".$it{background-image:url(\"$uri\")}\n") }
            }
            emojiClasses[ref.key] = cls
            return cls
        }

        /** 把文本中的 `[微笑]`、`[裂开]` 等内置表情标记渲染为内联表情图。 */
        suspend fun richText(text: String): String {
            val clean = ExportSupport.cleanXmlText(text.replace("\u0000", ""))
            if (catalog == null) return ExportSupport.htmlEscape(clean)
            return buildString {
                for (segment in catalog.split(clean)) {
                    when (segment) {
                        is EmojiSegment.Text -> append(ExportSupport.htmlEscape(segment.text))
                        is EmojiSegment.Emoji -> {
                            val cls = emojiClass(segment.ref)
                            if (cls != null) {
                                append("<span class=\"emoji ").append(cls).append("\" role=\"img\" aria-label=\"")
                                append(ExportSupport.htmlEscape(segment.token)).append("\"></span>")
                            } else {
                                append(ExportSupport.htmlEscape(segment.token))
                            }
                        }
                    }
                }
            }
        }
    }

    override suspend fun write(
        database: ChatDatabase,
        conversations: List<ExportConversation>,
        filter: MessageFilter,
        generatedAt: Long,
        output: OutputStream,
        onProgress: (done: Int, total: Int) -> Unit,
    ): ExportResult {
        val total = conversations.sumOf { it.messageCount }
        val writer = PrintWriter(BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8), 64 * 1024), false)
        val avatars = AvatarStore(mediaRepository, database, remote)
        val mediaStore = ExportMediaStore(mediaRepository, remote)
        val ctx = RenderContext(avatars, mediaStore, mediaStore.catalog())

        writer.print("<!DOCTYPE html>\n<html lang=\"zh-CN\">\n<head>\n")
        writer.print("<meta charset=\"utf-8\">\n<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n")
        writer.print("<title>微迹 · 微信聊天记录归档</title>\n<style>\n")
        writer.print(HTML_STYLE)
        writer.print("\n</style>\n</head>\n<body>\n")

        writer.print("<header class=\"hero\"><div class=\"hero-inner\">")
        writer.print("<div class=\"brand\"><span class=\"mark\">微</span><span>微迹 WeTrace</span></div>")
        writer.print("<h1>微信聊天记录归档</h1>")
        writer.print(
            "<p class=\"sub\">生成于 ${ExportSupport.htmlEscape(Formatters.formatDateTime(generatedAt))} · " +
                "${conversations.size} 个会话 · ${Formatters.formatCount(total)} 条消息</p>",
        )
        writer.print("</div></header>\n")

        // ---------------------------------------------------------------- 工具栏
        writer.print("<div class=\"toolbar-wrap\"><div class=\"toolbar\">")
        writer.print(
            "<div class=\"search-box\">" +
                "<svg class=\"search-ico\" viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" " +
                "stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><circle cx=\"11\" cy=\"11\" r=\"7\"/> " +
                "<path d=\"M20 20l-3.6-3.6\"/></svg>" +
                "<input id=\"q\" type=\"search\" placeholder=\"在归档中搜索消息或发送者…\" autocomplete=\"off\">" +
                "</div>",
        )
        writer.print("<div class=\"picker\">")
        writer.print(
            "<button id=\"convBtn\" class=\"conv-btn\" type=\"button\" aria-haspopup=\"listbox\" aria-expanded=\"false\">" +
                "<span id=\"convBtnAv\" class=\"conv-btn-av conv-btn-av-all\">全</span>" +
                "<span id=\"convBtnLabel\" class=\"conv-btn-label\">全部会话</span>" +
                "<svg class=\"chev\" viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2.2\" " +
                "stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\"><path d=\"M6 9l6 6 6-6\"/></svg>" +
                "</button>",
        )
        writer.print("<div id=\"convBackdrop\" class=\"conv-backdrop\" hidden></div>")
        writer.print("<div id=\"convPanel\" class=\"conv-panel\" role=\"listbox\" aria-label=\"选择会话\" hidden>")
        writer.print(
            "<div class=\"conv-panel-head\"><span>切换会话</span>" +
                "<button id=\"convClose\" type=\"button\" aria-label=\"关闭\">×</button></div><div class=\"conv-list\">",
        )
        writer.print(
            "<button type=\"button\" class=\"conv-item active\" role=\"option\" data-conv=\"\" data-name=\"全部会话\" " +
                "data-av=\"全\" data-av-class=\"\">" +
                "<span class=\"conv-item-av conv-item-av-all\">全</span>" +
                "<span class=\"conv-item-text\"><strong>全部会话</strong>" +
                "<small>${conversations.size} 个会话 · ${Formatters.formatCount(total)} 条消息</small></span>" +
                "<span class=\"conv-item-check\">✓</span></button>",
        )
        conversations.forEachIndexed { index, conversation ->
            val cls = ctx.avatarClass(conversation.talker)
            writer.print("<button type=\"button\" class=\"conv-item\" role=\"option\" data-conv=\"$index\" data-name=\"")
            writer.print(ExportSupport.htmlEscape(conversation.displayName))
            writer.print("\" data-av=\"")
            writer.print(ExportSupport.htmlEscape(AvatarPalette.initial(conversation.displayName, conversation.isGroup)))
            writer.print("\" data-av-class=\"")
            writer.print(cls.orEmpty())
            writer.print("\">")
            if (cls != null) {
                writer.print("<span class=\"conv-item-av $cls\"></span>")
            } else {
                val (start, end) = AvatarPalette.colorsFor(conversation.talker)
                writer.print(
                    "<span class=\"conv-item-av\" style=\"background:linear-gradient(135deg,${AvatarPalette.hex(start)},${AvatarPalette.hex(end)})\">" +
                        ExportSupport.htmlEscape(AvatarPalette.initial(conversation.displayName, conversation.isGroup)) +
                        "</span>",
                )
            }
            writer.print("<span class=\"conv-item-text\"><strong>")
            writer.print(ExportSupport.htmlEscape(conversation.displayName))
            writer.print("</strong><small>")
            writer.print("${Formatters.formatCount(conversation.messageCount)} 条消息 · ${if (conversation.isGroup) "群聊" else "单聊"}")
            writer.print("</small></span><span class=\"conv-item-check\">✓</span></button>")
        }
        writer.print("</div></div></div>")
        writer.print("<span id=\"count\" class=\"count\">共 ${Formatters.formatCount(total)} 条消息</span>")
        writer.print("</div></div>\n<main>\n")

        // ---------------------------------------------------------------- 会话与消息
        var done = 0
        conversations.forEachIndexed { index, conversation ->
            currentCoroutineContext().ensureActive()
            val (startColor, endColor) = AvatarPalette.colorsFor(conversation.talker)
            val initial = ExportSupport.htmlEscape(AvatarPalette.initial(conversation.displayName, conversation.isGroup))
            writer.print("<section class=\"conv\" data-conv=\"$index\">\n")
            writer.print("<div class=\"conv-head\">")
            val convClass = ctx.avatarClass(conversation.talker)
            if (convClass != null) {
                writer.print("<div class=\"avatar conv-avatar $convClass\"></div>")
            } else {
                writer.print(
                    "<div class=\"avatar conv-avatar\" style=\"background:linear-gradient(135deg,${AvatarPalette.hex(startColor)},${AvatarPalette.hex(endColor)})\">$initial</div>",
                )
            }
            writer.print("<div class=\"conv-title\"><h2>${ExportSupport.htmlEscape(conversation.displayName)}</h2>")
            writer.print(
                "<p><span>${Formatters.formatCount(conversation.messageCount)} 条消息</span>" +
                    "<span class=\"pill\">${if (conversation.isGroup) "群聊" else "单聊"}</span></p></div>",
            )
            writer.print("</div>\n<div class=\"msgs\">\n")

            var lastDay: LocalDate? = null
            database.forEachMessageAwait(conversation.talker, filter, generatedAt) { message ->
                val day = Formatters.dayKey(message.timestamp)
                if (day != lastDay) {
                    writer.print(
                        "<div class=\"day\"><span>${ExportSupport.htmlEscape(Formatters.formatDayFull(message.timestamp))}</span></div>\n",
                    )
                    lastDay = day
                }
                writeMessage(writer, message, conversation.isGroup, ctx)
                done++
                if (done % 25 == 0) {
                    currentCoroutineContext().ensureActive()
                    onProgress(done, total)
                }
            }
            writer.print("</div>\n</section>\n")
            onProgress(done, total)
        }

        writer.print("<div id=\"empty\" class=\"empty\" hidden>没有找到匹配的消息</div>\n</main>\n")
        val remoteUsed = remote?.hasSucceeded() == true
        val footerText = if (remoteUsed) {
            "由微迹生成 · 非文本媒体托管在你的媒体服务器 · 聊天文本未上传 · 原始数据库未被修改"
        } else {
            "由微迹在本地生成 · 未上传任何数据 · 原始数据库未被修改"
        }
        writer.print("<footer>$footerText</footer>\n")
        if (ctx.extraCss.isNotEmpty()) {
            writer.print("<style>\n")
            writer.print(ctx.extraCss.toString())
            writer.print("</style>\n")
        }
        writer.print("<script>\n")
        writer.print(HTML_SCRIPT)
        writer.print("\n</script>\n</body>\n</html>\n")
        writer.flush()
        avatars.recycle()
        return ExportResult(messageCount = done, conversationCount = conversations.size)
    }

    private suspend fun writeMessage(
        writer: PrintWriter,
        message: ChatMessage,
        isGroup: Boolean,
        ctx: RenderContext,
    ) {
        val search = ExportSupport.htmlEscape(
            (message.senderName + " " + message.text).lowercase(Locale.ROOT).replace(Regex("\\s+"), " "),
        )
        if (message.kind == MessageKind.SYSTEM) {
            writer.print("<div class=\"msg sys\" data-search=\"$search\"><div class=\"bubble\">")
            writer.print(ExportSupport.htmlEscape(message.text))
            writer.print("</div></div>\n")
            return
        }
        val classes = if (message.isSend) "msg me" else "msg other"
        val username = ctx.avatars.usernameFor(message.talker, isGroup, message.isSend, message.senderId)
        val cls = ctx.avatarClass(username)
        writer.print("<div class=\"$classes\" data-search=\"$search\">")
        if (cls != null) {
            writer.print("<div class=\"avatar msg-avatar $cls\"></div>")
        } else {
            val (startColor, endColor) = AvatarPalette.colorsFor(username ?: message.talker)
            val initial = ExportSupport.htmlEscape(AvatarPalette.initial(message.senderName, false))
            writer.print(
                "<div class=\"avatar msg-avatar\" style=\"background:linear-gradient(135deg,${AvatarPalette.hex(startColor)},${AvatarPalette.hex(endColor)})\">$initial</div>",
            )
        }
        writer.print("<div class=\"msg-body\">")
        writer.print(
            "<div class=\"meta\"><span class=\"sender\">${ExportSupport.htmlEscape(message.senderName)}</span>" +
                "<time>${ExportSupport.htmlEscape(Formatters.formatClock(message.timestamp))}</time></div>",
        )
        writer.print(renderBubble(message, ctx))
        writer.print("</div></div>\n")
    }

    private suspend fun renderBubble(message: ChatMessage, ctx: RenderContext): String {
        val plain = ExportSupport.cleanXmlText(message.text.replace("\u0000", ""))
        return when (message.kind) {
            MessageKind.IMAGE -> {
                val uri = ctx.mediaStore.imageUri(message.image?.hash)
                if (uri != null) {
                    val img = message.image
                    val ratio = if (img != null && img.width > 0 && img.height > 0) {
                        img.height.toFloat() / img.width
                    } else {
                        0.75f
                    }.coerceIn(0.5f, 1.5f)
                    val width = 264
                    val height = (width * ratio).toInt()
                    "<div class=\"bubble media-bubble\"><div class=\"media-frame\" style=\"width:${width}px;height:${height}px\">" +
                        "<img class=\"photo\" src=\"${ExportSupport.htmlEscape(uri)}\" alt=\"图片\" loading=\"lazy\"></div></div>"
                } else {
                    "<div class=\"bubble\">${ExportSupport.htmlEscape(plain.ifBlank { "[图片]" })}</div>"
                }
            }
            MessageKind.VIDEO -> {
                val fileName = message.video?.fileName
                val cover = ctx.mediaStore.videoUri(fileName)
                val videoUrl = ctx.mediaStore.uploadVideoFile(fileName)
                val seconds = message.video?.durationSeconds ?: 0
                val duration = if (seconds > 0) {
                    "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
                } else {
                    ""
                }
                if (videoUrl != null) {
                    "<div class=\"bubble media-bubble\"><div class=\"video-wrap\" style=\"width:264px\">" +
                        "<video class=\"video-player\" controls preload=\"metadata\" playsinline" +
                        (if (cover != null) " poster=\"${ExportSupport.htmlEscape(cover)}\"" else "") +
                        " src=\"${ExportSupport.htmlEscape(videoUrl)}\"></video>" +
                        (if (duration.isNotEmpty()) "<span class=\"dur\">$duration</span>" else "") +
                        "</div></div>"
                } else if (cover != null) {
                    "<div class=\"bubble media-bubble\"><div class=\"media-frame video-frame\" style=\"width:264px;height:149px\">" +
                        "<img class=\"photo\" src=\"${ExportSupport.htmlEscape(cover)}\" alt=\"视频\" loading=\"lazy\">" +
                        "<span class=\"play-btn\"><svg viewBox=\"0 0 24 24\" aria-hidden=\"true\"><path d=\"M8 5v14l11-7z\"/></svg></span>" +
                        (if (duration.isNotEmpty()) "<span class=\"dur\">$duration</span>" else "") +
                        "</div>" +
                        "<div class=\"media-note\">视频原文件未上传，仅显示封面（配置媒体服务器后可在网页中直接播放）</div>" +
                        "</div>"
                } else {
                    "<div class=\"bubble\">${ExportSupport.htmlEscape(plain.ifBlank { "[视频]" })}</div>"
                }
            }
            MessageKind.VOICE -> {
                val fileName = message.voice?.fileName
                val uri = ctx.mediaStore.voiceUri(fileName)
                val seconds = message.voice?.durationSeconds ?: 0
                if (uri != null) {
                    "<div class=\"bubble voice-bubble\"><audio class=\"voice-player\" controls preload=\"metadata\" src=\"" +
                        ExportSupport.htmlEscape(uri) + "\"></audio>" +
                        (if (seconds > 0) "<span class=\"voice-dur\">${seconds}″</span>" else "") +
                        "</div>"
                } else {
                    val fallback = plain.ifBlank { "[语音]" } + if (seconds > 0) " ${seconds}″" else ""
                    "<div class=\"bubble kind-voice\">${ExportSupport.htmlEscape(fallback)}</div>"
                }
            }
            MessageKind.STICKER -> {
                val uri = ctx.mediaStore.stickerUri(message.sticker?.md5, message.sticker?.remoteUrls.orEmpty())
                if (uri != null) {
                    "<div class=\"bubble sticker-bubble\"><img class=\"sticker\" src=\"${ExportSupport.htmlEscape(uri)}\" alt=\"表情\" loading=\"lazy\"></div>"
                } else {
                    "<div class=\"bubble\">${ExportSupport.htmlEscape(plain.ifBlank { "[表情]" })}</div>"
                }
            }
            MessageKind.APP, MessageKind.LINK, MessageKind.FILE -> {
                val app = message.app
                if (app != null && app.isFile) {
                    val title = app.title.trim().ifBlank { "未命名文件" }
                    val fileUri = ctx.mediaStore.fileUri(title)
                    val thumb = app.thumbHash?.let { ctx.mediaStore.imageUri(it) }
                    val ext = app.fileExt.trim().uppercase(Locale.ROOT)
                        .ifBlank { title.substringAfterLast('.', "").uppercase(Locale.ROOT) }
                    val meta = listOf(ext, if (app.totalLen > 0) Formatters.formatBytes(app.totalLen) else "", "文件")
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                    buildString {
                        append("<div class=\"bubble app-bubble file-bubble\"><div class=\"app-card\">")
                        append("<div class=\"app-main\"><div class=\"app-title\">")
                        append(ExportSupport.htmlEscape(title))
                        append("</div><div class=\"app-src\">").append(ExportSupport.htmlEscape(meta)).append("</div>")
                        if (fileUri != null) {
                            val isData = fileUri.startsWith("data:")
                            append("<div class=\"file-actions\">")
                            if (isData) {
                                append("<a class=\"file-btn\" href=\"").append(ExportSupport.htmlEscape(fileUri))
                                    .append("\" download=\"").append(ExportSupport.htmlEscape(title))
                                    .append("\">保存文件</a>")
                            } else {
                                append("<a class=\"file-btn\" href=\"").append(ExportSupport.htmlEscape(fileUri))
                                    .append("\" target=\"_blank\" rel=\"noopener\">打开 / 预览</a>")
                                append("<a class=\"file-btn ghost\" href=\"").append(ExportSupport.htmlEscape(fileUri))
                                    .append("?download=1\" target=\"_blank\" rel=\"noopener\">下载</a>")
                            }
                            append("</div>")
                        } else {
                            append("<div class=\"file-missing\">本机未找到该文件或未配置媒体服务器，无法打开</div>")
                        }
                        append("</div>")
                        if (thumb != null) {
                            append("<img class=\"app-thumb\" src=\"").append(ExportSupport.htmlEscape(thumb)).append("\" alt=\"\" loading=\"lazy\">")
                        }
                        append("</div></div>")
                    }
                } else if (app != null && (
                        app.title.isNotBlank() || app.description.isNotBlank() ||
                            (app.quote != null && (app.quote.senderName.isNotBlank() || app.quote.snippet.isNotBlank()))
                        )
                ) {
                    val thumb = app.thumbHash?.let { ctx.mediaStore.imageUri(it) }
                    val quote = app.quote
                    buildString {
                        append("<div class=\"bubble app-bubble\"><div class=\"app-card\">")
                        if (quote != null && (quote.senderName.isNotBlank() || quote.snippet.isNotBlank())) {
                            append("<div class=\"quote\">")
                            if (quote.senderName.isNotBlank()) {
                                append("<span>").append(ExportSupport.htmlEscape(quote.senderName)).append("</span>")
                            }
                            append(ExportSupport.htmlEscape(quote.snippet)).append("</div>")
                        }
                        append("<div class=\"app-main\">")
                        if (app.title.isNotBlank()) {
                            append("<div class=\"app-title\">")
                            append(ExportSupport.htmlEscape(app.title))
                            append("</div>")
                        }
                        if (app.description.isNotBlank()) {
                            append("<div class=\"app-desc\">").append(ExportSupport.htmlEscape(app.description)).append("</div>")
                        }
                        val foot = listOf(app.label, app.source).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                        if (foot.isNotEmpty()) {
                            append("<div class=\"app-src\">").append(ExportSupport.htmlEscape(foot)).append("</div>")
                        }
                        append("</div>")
                        if (thumb != null) {
                            append("<img class=\"app-thumb\" src=\"").append(ExportSupport.htmlEscape(thumb)).append("\" alt=\"\" loading=\"lazy\">")
                        }
                        append("</div></div>")
                    }
                } else {
                    "<div class=\"bubble\">${ExportSupport.htmlEscape(plain.ifBlank { "[应用消息]" })}</div>"
                }
            }
            MessageKind.TEXT -> "<div class=\"bubble\">${ctx.richText(plain.ifBlank { " " })}</div>"
            else -> "<div class=\"bubble kind-${message.kind.name.lowercase(Locale.ROOT)}\">${ExportSupport.htmlEscape(plain)}</div>"
        }
    }

    companion object {
        private val HTML_STYLE = """
:root {
  --bg: #F5F6F0;
  --card: #FFFFFF;
  --text: #1B2420;
  --muted: #6E7A73;
  --line: #E2E9E3;
  --chip: #EEF2EC;
  --other: #FFFFFF;
  --me1: #0F6B57;
  --me2: #1D8A71;
  --shadow: 0 12px 34px rgba(15, 60, 48, 0.08);
  --shadow-sm: 0 2px 8px rgba(15, 60, 48, 0.05);
  --input: #FFFFFF;
}
* { box-sizing: border-box; }
html { -webkit-text-size-adjust: 100%; }
[hidden] { display: none !important; }
body {
  margin: 0;
  background: var(--bg);
  color: var(--text);
  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", "Noto Sans CJK SC", sans-serif;
  line-height: 1.5;
  -webkit-font-smoothing: antialiased;
}
.hero {
  background: radial-gradient(circle at 85% 10%, rgba(184, 241, 221, 0.28), transparent 42%), linear-gradient(135deg, #0A473B 0%, #0F6B57 55%, #248A72 100%);
  color: #FFFFFF;
  padding: 38px 20px 50px;
  position: relative;
  overflow: hidden;
}
.hero::after {
  content: ""; position: absolute; left: -60px; bottom: -90px; width: 220px; height: 220px;
  border-radius: 50%; background: rgba(255, 255, 255, 0.05); pointer-events: none;
}
.hero-inner { max-width: 920px; margin: 0 auto; position: relative; }
.brand { display: flex; align-items: center; gap: 10px; font-size: 13px; letter-spacing: 0.08em; opacity: 0.9; }
.brand .mark {
  width: 30px; height: 30px; border-radius: 10px; background: rgba(255, 255, 255, 0.16);
  display: inline-flex; align-items: center; justify-content: center; font-weight: 700; font-size: 15px;
}
.hero h1 { margin: 22px 0 8px; font-size: clamp(26px, 4vw, 38px); font-weight: 700; letter-spacing: 0.01em; }
.hero .sub { margin: 0; font-size: 14px; opacity: 0.86; }

/* ---------------- 工具栏 ---------------- */
.toolbar-wrap {
  position: sticky; top: 0; z-index: 20;
  background: var(--bg);
  border-bottom: 1px solid var(--line); padding: 12px 16px;
}
.toolbar { max-width: 920px; margin: 0 auto; display: flex; gap: 10px; align-items: center; flex-wrap: wrap; }
.search-box { position: relative; flex: 1 1 240px; min-width: 180px; display: flex; align-items: center; }
.search-ico {
  position: absolute; left: 13px; width: 17px; height: 17px; color: var(--muted); pointer-events: none;
}
.toolbar input[type="search"] {
  width: 100%; height: 44px; border-radius: 14px; border: 1px solid var(--line); background: var(--input);
  color: var(--text); padding: 0 14px 0 38px; font-size: 14px; font-family: inherit; outline: none;
  -webkit-appearance: none; appearance: none; transition: border-color .15s ease, box-shadow .15s ease;
}
.toolbar input[type="search"]::placeholder { color: var(--muted); opacity: 0.8; }
.toolbar input[type="search"]:focus { border-color: var(--me1); box-shadow: 0 0 0 3px rgba(15, 107, 87, 0.12); }
.picker { position: relative; flex: 0 0 auto; }
.conv-btn {
  display: inline-flex; align-items: center; gap: 8px; height: 44px; padding: 0 12px 0 8px;
  border-radius: 14px; border: 1px solid var(--line); background: var(--input); color: var(--text);
  font-family: inherit; font-size: 14px; font-weight: 600; cursor: pointer; max-width: 240px;
  box-shadow: var(--shadow-sm); transition: border-color .15s ease;
}
.conv-btn:hover { border-color: var(--me1); }
.conv-btn-av {
  width: 28px; height: 28px; border-radius: 9px; flex: 0 0 28px; display: inline-flex;
  align-items: center; justify-content: center; font-size: 12px; font-weight: 700; color: #FFFFFF;
  background-size: cover; background-position: center; overflow: hidden;
}
.conv-btn-av-all { background: linear-gradient(135deg, var(--me1), #2FA98C); }
.conv-btn-label { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; max-width: 132px; }
.conv-btn .chev { width: 16px; height: 16px; color: var(--muted); flex: 0 0 auto; transition: transform .18s ease; }
.conv-btn[aria-expanded="true"] .chev { transform: rotate(180deg); }
.conv-btn[aria-expanded="true"] { border-color: var(--me1); }
.conv-backdrop { position: fixed; inset: 0; background: rgba(10, 30, 24, 0.28); z-index: 30; }
.conv-panel {
  position: absolute; right: 0; top: calc(100% + 8px); z-index: 40; width: 340px; max-width: calc(100vw - 32px);
  background: var(--card); border: 1px solid var(--line); border-radius: 20px;
  box-shadow: 0 24px 60px rgba(10, 40, 30, 0.22); overflow: hidden;
  animation: panel-in .16s ease;
}
@keyframes panel-in { from { opacity: 0; transform: translateY(-4px) scale(0.985); } to { opacity: 1; transform: none; } }
.conv-panel-head {
  display: flex; align-items: center; justify-content: space-between; padding: 12px 14px 8px;
  font-size: 12px; color: var(--muted); letter-spacing: 0.05em;
}
.conv-panel-head button {
  border: 0; background: var(--chip); color: var(--muted); width: 26px; height: 26px; border-radius: 50%;
  font-size: 16px; line-height: 1; cursor: pointer; display: none; align-items: center; justify-content: center;
}
.conv-list { max-height: min(60vh, 420px); overflow-y: auto; padding: 0 8px 8px; -webkit-overflow-scrolling: touch; }
.conv-item {
  display: flex; align-items: center; gap: 10px; width: 100%; padding: 9px 10px; border: 0; border-radius: 14px;
  background: transparent; font-family: inherit; text-align: left; cursor: pointer; color: var(--text);
  transition: background .12s ease;
}
.conv-item:hover { background: var(--chip); }
.conv-item.active { background: var(--chip); background: color-mix(in srgb, var(--me1) 10%, var(--card)); }
.conv-item-av {
  width: 38px; height: 38px; border-radius: 12px; flex: 0 0 38px; display: inline-flex; align-items: center;
  justify-content: center; font-size: 15px; font-weight: 700; color: #FFFFFF;
  background-size: cover; background-position: center; overflow: hidden;
}
.conv-item-av-all { background: linear-gradient(135deg, var(--me1), #2FA98C); font-size: 13px; }
.conv-item-text { flex: 1 1 auto; min-width: 0; display: flex; flex-direction: column; }
.conv-item-text strong { font-size: 14px; font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.conv-item-text small { font-size: 11px; color: var(--muted); margin-top: 2px; }
.conv-item-check { color: var(--me1); font-weight: 700; font-size: 15px; opacity: 0; flex: 0 0 auto; }
.conv-item.active .conv-item-check { opacity: 1; }
.count { font-size: 13px; color: var(--muted); white-space: nowrap; margin-left: auto; font-variant-numeric: tabular-nums; }

/* ---------------- 会话与消息 ---------------- */
main { max-width: 920px; margin: 22px auto 0; padding: 0 16px; }
.conv {
  background: var(--card); border: 1px solid var(--line); border-radius: 26px; padding: 20px 20px 18px;
  margin-bottom: 22px; box-shadow: var(--shadow);
}
.conv-head { display: flex; align-items: center; gap: 13px; padding-bottom: 14px; border-bottom: 1px solid var(--line); }
.avatar {
  width: 48px; height: 48px; border-radius: 16px; flex: 0 0 48px; color: #FFFFFF; overflow: hidden;
  display: flex; align-items: center; justify-content: center; font-size: 19px; font-weight: 700;
  background-color: var(--chip); background-size: cover; background-position: center;
}
.conv-avatar { width: 52px; height: 52px; flex: 0 0 52px; border-radius: 17px; font-size: 20px; box-shadow: var(--shadow-sm); }
.conv-title { min-width: 0; }
.conv-head h2 { margin: 0; font-size: 18px; font-weight: 700; word-break: break-word; }
.conv-head p { margin: 4px 0 0; font-size: 12px; color: var(--muted); display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.pill {
  display: inline-flex; align-items: center; padding: 2px 9px; border-radius: 999px;
  background: var(--chip); color: var(--me1); font-size: 11px; font-weight: 600;
}
.msgs { margin-top: 16px; }
.day { text-align: center; margin: 18px 0 10px; }
.day span {
  display: inline-block; padding: 4px 13px; border-radius: 999px; background: var(--chip);
  color: var(--muted); font-size: 12px; letter-spacing: 0.02em;
}
.msg { display: flex; align-items: flex-start; gap: 10px; margin: 12px 0; max-width: 100%; }
.msg.me { flex-direction: row-reverse; }
.msg-avatar { width: 38px; height: 38px; border-radius: 12px; flex: 0 0 38px; font-size: 15px; }
.msg-body { display: flex; flex-direction: column; align-items: flex-start; min-width: 0; max-width: 80%; }
.msg.me .msg-body { align-items: flex-end; }
.meta { display: flex; gap: 7px; align-items: center; margin: 0 6px 4px; font-size: 11px; color: var(--muted); }
.meta .sender { font-weight: 600; }
.msg.me .meta { flex-direction: row-reverse; }
.bubble {
  padding: 10px 14px; border-radius: 18px; font-size: 15px; line-height: 1.62; max-width: 100%;
  white-space: pre-wrap; overflow-wrap: anywhere; word-break: break-word;
  background: var(--other); border: 1px solid var(--line); border-bottom-left-radius: 6px;
  box-shadow: var(--shadow-sm);
}
.msg.me .bubble {
  background: linear-gradient(135deg, var(--me1), var(--me2)); color: #FFFFFF; border-color: transparent;
  border-bottom-left-radius: 18px; border-bottom-right-radius: 6px;
  box-shadow: 0 8px 20px rgba(15, 107, 87, 0.18);
}
.msg.sys { display: flex; justify-content: center; margin: 12px auto; max-width: 100%; }
.msg.sys .bubble {
  background: var(--chip); border: none; color: var(--muted); font-size: 12px; text-align: center;
  padding: 4px 13px; border-radius: 999px; max-width: 100%; white-space: pre-wrap; box-shadow: none;
}
.emoji {
  display: inline-block; width: 1.45em; height: 1.45em; vertical-align: -0.34em;
  background-size: contain; background-repeat: no-repeat; background-position: center; margin: 0 1px;
}
.media-bubble { padding: 4px; background: var(--card) !important; border: 1px solid var(--line) !important; }
.msg.me .media-bubble { background: var(--card) !important; border-color: var(--line) !important; box-shadow: var(--shadow-sm); }
.media-frame {
  position: relative; border-radius: 15px; overflow: hidden; background: var(--chip);
  max-width: 100%; line-height: 0;
}
.media-frame .photo { width: 100%; height: 100%; object-fit: cover; display: block; }
.video-wrap { position: relative; border-radius: 15px; overflow: hidden; background: #000; max-width: 100%; line-height: 0; }
.video-player { width: 100%; height: auto; max-height: 360px; display: block; border-radius: 15px; background: #000; }
.voice-bubble {
  display: inline-flex; align-items: center; gap: 8px; padding: 6px 10px; max-width: 100%;
  background: var(--card) !important; border: 1px solid var(--line) !important; box-shadow: var(--shadow-sm);
  white-space: normal;
}
.msg.me .voice-bubble { background: var(--card) !important; border-color: var(--line) !important; box-shadow: var(--shadow-sm); }
.voice-player { height: 38px; width: 220px; max-width: 58vw; display: block; }
.voice-dur { font-size: 12px; color: var(--muted); white-space: nowrap; }
.media-note { font-size: 11px; color: var(--muted); line-height: 1.5; padding: 6px 4px 2px; white-space: normal; max-width: 264px; }
.file-actions { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 8px; }
.file-btn {
  display: inline-flex; align-items: center; padding: 6px 12px; border-radius: 10px;
  background: var(--me1); color: #FFFFFF !important; font-size: 12px; font-weight: 600; text-decoration: none;
}
.file-btn:hover { text-decoration: none; opacity: 0.9; }
.file-btn.ghost { background: var(--chip); color: var(--me1) !important; }
.file-missing { font-size: 11px; color: var(--muted); margin-top: 6px; line-height: 1.5; }
.play-btn {
  position: absolute; left: 50%; top: 50%; width: 46px; height: 46px; margin: -23px 0 0 -23px;
  border-radius: 50%; background: rgba(0, 0, 0, 0.44); display: flex; align-items: center; justify-content: center;
  -webkit-backdrop-filter: blur(4px); backdrop-filter: blur(4px);
}
.play-btn svg { width: 24px; height: 24px; fill: #FFFFFF; margin-left: 2px; }
.dur {
  position: absolute; right: 8px; bottom: 8px; padding: 2px 8px; border-radius: 999px;
  background: rgba(0, 0, 0, 0.5); color: #FFFFFF; font-size: 11px; line-height: 1.5;
}
.sticker-bubble {
  background: transparent !important; border: none !important; box-shadow: none !important; padding: 2px !important;
}
.sticker { display: block; max-width: 132px; max-height: 132px; border-radius: 8px; }
.app-bubble { padding: 12px 14px; min-width: 200px; }
.app-card { display: flex; gap: 12px; align-items: stretch; }
.app-main { min-width: 0; flex: 1 1 auto; display: flex; flex-direction: column; gap: 4px; }
.app-title { font-size: 15px; font-weight: 600; line-height: 1.45; white-space: normal; }
.app-desc { font-size: 12.5px; color: var(--muted); line-height: 1.5; white-space: pre-wrap; overflow-wrap: anywhere; }
.msg.me .app-desc { color: rgba(255, 255, 255, 0.82); }
.app-src { font-size: 11px; color: var(--muted); margin-top: 2px; }
.msg.me .app-src { color: rgba(255, 255, 255, 0.78); }
.app-thumb { width: 56px; height: 56px; border-radius: 12px; object-fit: cover; flex: 0 0 56px; background: var(--chip); }
.quote {
  font-size: 12px; color: var(--muted); background: rgba(0, 0, 0, 0.05); border-radius: 10px;
  padding: 6px 10px; margin-bottom: 8px; white-space: normal; line-height: 1.5;
}
.quote span { font-weight: 600; margin-right: 6px; }
.msg.me .quote { color: rgba(255, 255, 255, 0.86); background: rgba(255, 255, 255, 0.16); }
.empty { text-align: center; color: var(--muted); padding: 48px 16px 64px; font-size: 14px; }
footer { text-align: center; color: var(--muted); font-size: 12px; padding: 8px 16px 40px; }

@media (max-width: 640px) {
  .hero { padding: 28px 18px 38px; }
  .conv { padding: 16px 14px 14px; border-radius: 22px; }
  .msg-body { max-width: 84%; }
  .count { width: 100%; margin-left: 0; }
  .conv-panel {
    position: fixed; left: 12px; right: 12px; bottom: 12px; top: auto; width: auto; max-width: none;
    border-radius: 24px; animation: sheet-in .2s ease;
  }
  @keyframes sheet-in { from { opacity: 0; transform: translateY(18px); } to { opacity: 1; transform: none; } }
  .conv-panel-head button { display: inline-flex; }
  .conv-list { max-height: 62vh; padding-bottom: 12px; }
  .conv-backdrop { background: rgba(10, 30, 24, 0.38); }
  .conv-btn { max-width: 190px; }
  .conv-btn-label { max-width: 92px; }
}
@media (prefers-color-scheme: dark) {
  :root {
    --bg: #0D1311; --card: #141D19; --text: #E6EEE9; --muted: #93A39B; --line: #25332D;
    --chip: #1D2A25; --other: #1B2621; --me1: #1B8068; --me2: #29A486; --shadow: none;
    --shadow-sm: none; --input: #141D19;
  }
  .hero { background: radial-gradient(circle at 85% 10%, rgba(63, 160, 134, 0.25), transparent 42%), linear-gradient(135deg, #082E27 0%, #0C4F42 55%, #156B59 100%); }
  .conv-panel { box-shadow: 0 24px 60px rgba(0, 0, 0, 0.5); }
  .msg.me .bubble { box-shadow: none; }
}
@media print {
  .toolbar-wrap, .conv-panel, .conv-backdrop { display: none !important; }
  body { background: #FFFFFF; }
  .conv { box-shadow: none; break-inside: auto; }
  .msg { break-inside: avoid; }
}
        """.trimIndent()

        private val HTML_SCRIPT = """
(function () {
  var q = document.getElementById('q');
  var btn = document.getElementById('convBtn');
  var panel = document.getElementById('convPanel');
  var backdrop = document.getElementById('convBackdrop');
  var closeBtn = document.getElementById('convClose');
  var btnLabel = document.getElementById('convBtnLabel');
  var btnAv = document.getElementById('convBtnAv');
  var count = document.getElementById('count');
  var empty = document.getElementById('empty');
  var sections = Array.prototype.slice.call(document.querySelectorAll('.conv'));
  var days = Array.prototype.slice.call(document.querySelectorAll('.day'));
  var items = Array.prototype.slice.call(document.querySelectorAll('.conv-item'));
  var selected = '';

  function setPanel(open) {
    panel.hidden = !open;
    backdrop.hidden = !open;
    btn.setAttribute('aria-expanded', open ? 'true' : 'false');
    if (open) {
      var active = panel.querySelector('.conv-item.active');
      if (active && active.scrollIntoView) active.scrollIntoView({ block: 'nearest' });
    }
  }

  function selectItem(item) {
    selected = item.getAttribute('data-conv') || '';
    items.forEach(function (it) { it.classList.toggle('active', it === item); });
    btnLabel.textContent = item.getAttribute('data-name') || '全部会话';
    var avClass = item.getAttribute('data-av-class') || '';
    btnAv.className = 'conv-btn-av ' + (avClass ? avClass : 'conv-btn-av-all');
    btnAv.textContent = avClass ? '' : (item.getAttribute('data-av') || '全');
    setPanel(false);
    apply();
    try { window.scrollTo({ top: 0, behavior: 'smooth' }); } catch (e) { window.scrollTo(0, 0); }
  }

  function apply() {
    var term = q.value.trim().toLowerCase();
    var filtering = term.length > 0 || selected.length > 0;
    var visible = 0;
    sections.forEach(function (section) {
      var convOk = selected.length === 0 || section.getAttribute('data-conv') === selected;
      var local = 0;
      section.querySelectorAll('.msg').forEach(function (msg) {
        var haystack = (msg.getAttribute('data-search') || msg.textContent || '').toLowerCase();
        var ok = convOk && (term.length === 0 || haystack.indexOf(term) !== -1);
        msg.style.display = ok ? '' : 'none';
        if (ok) local++;
      });
      section.style.display = (convOk && local > 0) ? '' : 'none';
      visible += local;
    });
    days.forEach(function (day) { day.style.display = filtering ? 'none' : ''; });
    count.textContent = (filtering ? '匹配 ' : '共 ') + visible.toLocaleString('zh-CN') + ' 条消息';
    empty.hidden = visible !== 0;
  }

  btn.addEventListener('click', function (e) {
    e.stopPropagation();
    setPanel(panel.hidden);
  });
  backdrop.addEventListener('click', function () { setPanel(false); });
  closeBtn.addEventListener('click', function () { setPanel(false); });
  items.forEach(function (item) {
    item.addEventListener('click', function () { selectItem(item); });
  });
  document.addEventListener('click', function (e) {
    if (panel.hidden) return;
    if (panel.contains(e.target) || btn.contains(e.target)) return;
    setPanel(false);
  });
  document.addEventListener('keydown', function (e) {
    if (e.key === 'Escape') setPanel(false);
  });
  q.addEventListener('input', apply);
  apply();
})();
        """.trimIndent()
    }
}
