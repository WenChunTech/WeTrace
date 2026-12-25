package com.wetrace.app.data.db

import com.wetrace.app.data.model.AppContent
import com.wetrace.app.data.model.ImageContent
import com.wetrace.app.data.model.MessageKind
import com.wetrace.app.data.model.QuoteContent
import com.wetrace.app.data.model.StickerContent
import com.wetrace.app.data.model.VideoContent
import com.wetrace.app.data.model.VoiceContent
import java.util.Base64
import java.util.Locale
import kotlin.math.roundToInt

data class ParsedContent(
    val text: String,
    val kind: MessageKind,
    val image: ImageContent? = null,
    val voice: VoiceContent? = null,
    val video: VideoContent? = null,
    val sticker: StickerContent? = null,
    val app: AppContent? = null,
)

/**
 * 把微信 message.content 的原始内容（纯文本或 XML）转换为可读文本与结构化媒体信息。
 * 这里不访问 Android API，便于 JVM 单元测试。
 */
object MessageParser {
    /** 群聊正文前缀：`wxid:\n`、`wxid: <msg>`、`wxid:<msg>`。 */
    private val GROUP_PREFIX_NEWLINE = Regex("^([A-Za-z0-9_\\-@.]{2,80}):\\r?\\n")
    private val GROUP_PREFIX_XML = Regex("^([A-Za-z0-9_\\-@.]{2,80}):[ \\t]*(?=<)")
    /** 群聊语音/视频/表情前缀：`wxid:25180:1\n`、`wxid:0:0\n`、`wxid:0:1:<md5>:<msg>...`。 */
    private val GROUP_PREFIX_COLONS = Regex("^([A-Za-z0-9_\\-@.]{2,80}):(?=\\d+:\\d+)")
    private val THUMB_HASH = Regex("(?i)th_([0-9a-f]{16,64})")
    private val HEX_HASH = Regex("(?i)^[0-9a-f]{16,64}$")
    private val VOICE_PREFIX_LENGTH = Regex("(?:^|\\n)[^<\\n:]*:(\\d+):\\d+(?:\\D|$)")
    private val STICKER_MD5_PREFIX = Regex("(?i)0:0:([0-9a-f]{32})")
    private val EMBEDDED_URL = Regex("https?://[A-Za-z0-9\\-._~:/?#\\[\\]@!$&'()+,;=%]+")

    /**
     * 微信 8.0.80 起 type 列高位可能携带来源/版本标记（例如 0x11000031 实际为 49 应用消息），
     * 解析与筛选统一取低 16 位作为真实消息类型。
     */
    fun normalizeType(type: Int): Int = type and 0xFFFF

    /**
     * 群聊收到的消息正文通常以发送者用户名开头，这里拆出发送者与正文。
     * 兼容 `wxid_xxx:\n`、`wxid_xxx: <msg>`、`wxid_xxx:25180:1\n`、`wxid_xxx:0:1:md5:<msg>` 等格式。
     */
    fun splitGroupSender(talker: String, isSend: Boolean, type: Int, raw: String): Pair<String?, String> {
        if (isSend || !talker.endsWith("@chatroom")) return null to raw
        val realType = normalizeType(type)
        if (realType == 10000 || realType == 10002) return null to raw
        val trimmedStart = raw.trimStart()
        if (trimmedStart.startsWith("<")) return null to raw

        GROUP_PREFIX_NEWLINE.find(raw)?.let { match ->
            return match.groupValues[1] to raw.substring(match.range.last + 1)
        }
        GROUP_PREFIX_XML.find(raw)?.let { match ->
            return match.groupValues[1] to raw.substring(match.range.last + 1)
        }
        GROUP_PREFIX_COLONS.find(raw)?.let { match ->
            val sender = match.groupValues[1]
            // 只去掉发送者前缀，保留 `25180:1` / `0:0` / `0:1:md5:...` 供后续解析。
            return sender to raw.substring(sender.length + 1)
        }
        return null to raw
    }

    fun parse(type: Int, rawContent: String, imgPath: String? = null): ParsedContent {
        val raw = rawContent.replace("\u0000", "")
        return when (normalizeType(type)) {
            1 -> ParsedContent(raw.trim().ifBlank { "[空消息]" }, MessageKind.TEXT)
            3 -> parseImage(raw, imgPath)
            34 -> parseVoice(raw, imgPath)
            37 -> ParsedContent("[好友请求]", MessageKind.OTHER)
            42 -> {
                val name = extractAttr(raw, "nickname")
                ParsedContent(if (name.isBlank()) "[名片]" else "[名片] $name", MessageKind.OTHER)
            }
            43 -> parseVideo(raw, imgPath)
            47 -> parseSticker(raw, imgPath)
            48 -> {
                val label = extractAttr(raw, "label").ifBlank { extractAttr(raw, "poiname") }
                ParsedContent(if (label.isBlank()) "[位置]" else "[位置] $label", MessageKind.OTHER)
            }
            49 -> parseAppMessage(raw, imgPath)
            50 -> ParsedContent("[语音通话]", MessageKind.OTHER)
            64 -> ParsedContent(raw.trim().ifBlank { "[语音通话]" }, MessageKind.SYSTEM)
            10000 -> parseSystem(raw)
            10002 -> parseRevokeOrSystem(raw)
            in 10001..19999 -> parseSystem(raw)
            else -> ParsedContent("[消息类型 $type]", MessageKind.OTHER)
        }
    }

    /** 从 imgPath 中提取图片/缩略图 hash：`THUMBNAIL_DIRPATH://th_<32hex>`。 */
    fun imageHashFrom(imgPath: String?): String? {
        val value = imgPath?.trim().orEmpty()
        if (value.isEmpty()) return null
        THUMB_HASH.find(value)?.let { return it.groupValues[1].lowercase(Locale.US) }
        val tail = value.substringAfterLast('/').substringBefore('?').trim()
        return if (HEX_HASH.matches(tail)) tail.lowercase(Locale.US) else null
    }

    private fun parseImage(raw: String, imgPath: String?): ParsedContent {
        val hash = imageHashFrom(imgPath)
        val md5 = extractAttr(raw, "md5").ifBlank { extractAttr(raw, "originsourcemd5") }
        val width = extractAttr(raw, "cdnthumbwidth").toIntOrNull() ?: 0
        val height = extractAttr(raw, "cdnthumbheight").toIntOrNull() ?: 0
        val length = extractAttr(raw, "length").toLongOrNull() ?: 0L
        return ParsedContent(
            text = "[图片]",
            kind = MessageKind.IMAGE,
            image = ImageContent(hash = hash, md5 = md5, width = width, height = height, fileSize = length),
        )
    }

    private fun parseVoice(raw: String, imgPath: String?): ParsedContent {
        val attrLength = (extractTag(raw, "voicelength").ifBlank { extractAttr(raw, "voicelength") })
            .toLongOrNull() ?: 0L
        val prefixLength = VOICE_PREFIX_LENGTH.find(raw)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val length = if (attrLength > 0) attrLength else prefixLength
        val fileName = imgPath?.trim().orEmpty()
        if (length <= 0) {
            return ParsedContent(
                text = "[语音]",
                kind = MessageKind.VOICE,
                voice = VoiceContent(fileName = fileName, durationMs = 0),
            )
        }
        val seconds = if (length > 60) (length / 1000.0).roundToInt().coerceAtLeast(1) else length.toInt()
        val durationMs = if (length > 60) length.toInt() else (length * 1000).toInt()
        return ParsedContent(
            text = "[语音 $seconds″]",
            kind = MessageKind.VOICE,
            voice = VoiceContent(fileName = fileName, durationMs = durationMs),
        )
    }

    private fun parseVideo(raw: String, imgPath: String?): ParsedContent {
        val length = (extractAttr(raw, "playlength").ifBlank { extractTag(raw, "playlength") })
            .toLongOrNull() ?: 0L
        val seconds = when {
            length <= 0 -> 0
            length > 3600 -> (length / 1000).toInt()
            else -> length.toInt()
        }
        val fileName = imgPath?.trim().orEmpty()
        val text = when {
            seconds <= 0 -> "[视频]"
            seconds >= 60 -> String.format(Locale.US, "[视频 %d:%02d]", seconds / 60, seconds % 60)
            else -> "[视频 ${seconds}″]"
        }
        return ParsedContent(
            text = text,
            kind = MessageKind.VIDEO,
            video = VideoContent(fileName = fileName, durationSeconds = seconds, thumbName = fileName),
        )
    }

    private fun parseSticker(raw: String, imgPath: String?): ParsedContent {
        val desc = extractAttr(raw, "desc")
        val md5 = extractAttr(raw, "md5")
            .ifBlank { extractAttr(raw, "androidmd5") }
            .ifBlank { imgPath?.trim().orEmpty() }
            .ifBlank { Regex("(?i)(?:^|:)([0-9a-f]{32}):").find(raw)?.groupValues?.get(1).orEmpty() }
        val width = extractAttr(raw, "width").toIntOrNull() ?: 0
        val height = extractAttr(raw, "height").toIntOrNull() ?: 0
        return ParsedContent(
            text = if (desc.isBlank()) "[表情]" else "[表情] $desc",
            kind = MessageKind.STICKER,
            sticker = StickerContent(md5 = md5, description = desc, width = width, height = height),
        )
    }

    /**
     * appmsg type=8 的“表情”消息：微信把表情包/大表情以 `<type>8</type>` 的应用消息保存，
     * 资源标识在 `<appattach><emoticonmd5>`，远程地址在 `<emojiinfo>`（base64 protobuf）里。
     * 本机 emoji 目录通常没有下载过这类表情，需要按 md5 到微信 CDN 按需获取。
     */
    private fun parseStickerFromAppMessage(raw: String, head: String, title: String, des: String): ParsedContent? {
        val md5 = extractTag(raw, "emoticonmd5")
            .ifBlank { STICKER_MD5_PREFIX.find(raw)?.groupValues?.get(1).orEmpty() }
            .trim()
            .lowercase(Locale.US)
        if (!HEX_HASH.matches(md5)) return null
        val width = extractTag(raw, "cdnthumbwidth").toIntOrNull() ?: 0
        val height = extractTag(raw, "cdnthumbheight").toIntOrNull() ?: 0
        val description = title.ifBlank { des }
        return ParsedContent(
            text = head,
            kind = MessageKind.STICKER,
            sticker = StickerContent(
                md5 = md5,
                description = description,
                width = width,
                height = height,
                remoteUrls = parseEmojiInfoUrls(raw),
            ),
        )
    }

    /** 解码 `<emojiinfo>` 中的 base64 protobuf，提取微信 CDN 下载地址（优先 md5 对应的明文 GIF）。 */
    private fun parseEmojiInfoUrls(raw: String): List<String> {
        val encoded = extractTag(raw, "emojiinfo").replace(Regex("\\s+"), "")
        if (encoded.isEmpty()) return emptyList()
        val bytes = runCatching { Base64.getDecoder().decode(encoded) }
            .recoverCatching { Base64.getUrlDecoder().decode(encoded) }
            .getOrNull() ?: return emptyList()
        val text = String(bytes, Charsets.ISO_8859_1)
        return EMBEDDED_URL.findAll(text).map { it.value }.distinct().toList()
    }

    private fun parseAppMessage(raw: String, imgPath: String?): ParsedContent {
        val title = extractTag(raw, "title")
        val des = extractTag(raw, "des")
        val appType = extractTag(raw, "type").toIntOrNull() ?: 0
        val label = appLabel(appType)
        val kind = when (appType) {
            5 -> MessageKind.LINK
            6 -> MessageKind.FILE
            else -> MessageKind.APP
        }
        val url = extractTag(raw, "url")
        val source = extractTag(raw, "sourcedisplayname")
        val sourceUser = extractTag(raw, "sourceusername")
        val fileExt = extractTag(raw, "fileext")
        val totalLen = extractTag(raw, "totallen").toLongOrNull() ?: 0L
        val thumbHash = imageHashFrom(imgPath)

        val quote: QuoteContent? = if (appType == 57) parseQuote(raw) else null

        val head = when {
            title.isNotBlank() -> "[$label] $title"
            des.isNotBlank() -> "[$label] $des"
            quote != null && quote.snippet.isNotBlank() -> "[$label] ${quote.snippet}"
            else -> "[$label]"
        }
        val quoteLine = if (appType == 57 && quote != null && (quote.senderName.isNotBlank() || quote.snippet.isNotBlank())) {
            val who = quote.senderName
            val body = quote.snippet
            "\n> " + when {
                who.isNotBlank() && body.isNotBlank() -> "$who: $body"
                who.isNotBlank() -> who
                else -> body
            }
        } else {
            ""
        }
        val extra = when {
            appType == 6 -> if (totalLen > 0) " (${formatBytes(totalLen)})" else ""
            des.isNotBlank() && des != title -> "\n$des$quoteLine"
            else -> quoteLine
        }
        val app = AppContent(
            appType = appType,
            title = title,
            description = des,
            url = url,
            source = source,
            sourceUser = sourceUser,
            fileExt = fileExt,
            totalLen = totalLen,
            thumbHash = thumbHash,
            quote = quote,
            label = label,
        )
        if (appType == 8) {
            parseStickerFromAppMessage(raw, head, title, des)?.let { return it }
        }
        return ParsedContent(
            text = head + extra,
            kind = kind,
            app = app,
        )
    }

    private fun parseQuote(raw: String): QuoteContent? {
        val refer = extractTag(raw, "refermsg")
        if (refer.isBlank()) return null
        val refType = extractTag(refer, "type").toIntOrNull() ?: 0
        val name = extractTag(refer, "displayname")
        val content = extractTag(refer, "content")
        val snippet = quoteSnippet(refType, content)
        return QuoteContent(senderName = name, snippet = snippet, type = refType)
    }

    private fun quoteSnippet(type: Int, content: String): String {
        val trimmed = content.trim()
        val summary = when (normalizeType(type)) {
            1 -> trimmed
            3 -> "[图片]"
            34 -> if (trimmed.isBlank()) "[语音]" else parseVoice(trimmed, null).text
            43 -> if (trimmed.isBlank()) "[视频]" else parseVideo(trimmed, null).text
            47 -> if (trimmed.isBlank()) "[表情]" else parseSticker(trimmed, null).text
            48 -> "[位置]"
            42 -> "[名片]"
            49 -> if (trimmed.startsWith("<")) parseAppMessage(trimmed, null).text else trimmed.ifBlank { "[应用消息]" }
            else -> if (trimmed.startsWith("<")) stripTags(trimmed) else trimmed
        }
        val singleLine = summary.replace(Regex("\\s+"), " ").trim()
        return if (singleLine.length > 240) singleLine.take(240) + "…" else singleLine
    }

    private fun appLabel(appType: Int): String = when (appType) {
        4 -> "音乐"
        5 -> "链接"
        6 -> "文件"
        8 -> "表情"
        19 -> "聊天记录"
        33, 36 -> "小程序"
        51, 62 -> "视频号"
        53 -> "接龙"
        57 -> "引用"
        63 -> "视频号直播"
        87 -> "群公告"
        2000 -> "转账"
        2001 -> "红包"
        else -> "应用消息"
    }

    private fun parseSystem(raw: String): ParsedContent {
        val text = if (raw.trimStart().startsWith("<")) {
            extractTag(raw, "content").ifBlank { extractTag(raw, "title") }.ifBlank { stripTags(raw) }
        } else {
            raw.trim()
        }
        return ParsedContent(text.ifBlank { "[系统消息]" }, MessageKind.SYSTEM)
    }

    private fun parseRevokeOrSystem(raw: String): ParsedContent {
        val lower = raw.lowercase(Locale.US)
        if ("revokemsg" in lower) {
            val replace = extractTag(raw, "replacemsg")
            return ParsedContent(replace.ifBlank { "撤回了一条消息" }, MessageKind.SYSTEM)
        }
        return parseSystem(raw)
    }

    /** 提取 XML 中第一个指定标签的文本内容（支持 CDATA 与实体转义，跳过 `<tag />` 自闭合标签）。 */
    fun extractTag(xml: String, tag: String): String {
        val open = Regex("(?is)<$tag(?:\\s[^>]*)?>")
        var from = 0
        while (true) {
            val match = open.find(xml, from) ?: return ""
            val afterOpen = match.range.last + 1
            // 自闭合标签（如引用消息 appmsg 中的 <content />）不能当作起始标签，否则会吞掉后面 refermsg 里的同名闭合标签。
            if (match.value.endsWith("/>")) {
                from = afterOpen
                continue
            }
            val close = xml.indexOf("</$tag>", afterOpen, ignoreCase = true)
            if (close < 0) return ""
            return unescapeXml(unwrapCdata(xml.substring(afterOpen, close))).trim()
        }
    }

    fun extractAttr(xml: String, name: String): String {
        val regex = Regex("""(?i)(?<![A-Za-z0-9_])$name\s*=\s*(?:"([^"]*)"|'([^']*)')""")
        val match = regex.find(xml) ?: return ""
        val value = match.groupValues[1].ifEmpty { match.groupValues[2] }
        return unescapeXml(value).trim()
    }

    fun stripTags(xml: String): String {
        val withoutCdata = unwrapCdata(xml)
        val withBreaks = Regex("(?i)<br\\s*/?>").replace(withoutCdata, "\n")
        val stripped = Regex("<[^>]+>").replace(withBreaks, "")
        return unescapeXml(stripped).trim()
    }

    private fun unwrapCdata(text: String): String =
        text.replace("<![CDATA[", "").replace("]]>", "")

    fun unescapeXml(text: String): String {
        if ('&' !in text) return text
        var result = Regex("""&#x([0-9a-fA-F]+);""").replace(text) { match ->
            match.groupValues[1].toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: match.value
        }
        result = Regex("""&#(\d+);""").replace(result) { match ->
            match.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: match.value
        }
        return result
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
        bytes >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
        bytes >= 1L shl 10 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
