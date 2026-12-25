package com.wetrace.app.data.export

import android.graphics.Bitmap
import android.util.Base64
import com.wetrace.app.data.media.EmojiCatalog
import com.wetrace.app.data.media.EmojiRef
import com.wetrace.app.data.media.EmojiSegment
import com.wetrace.app.data.media.MediaRepository
import com.wetrace.app.data.media.StickerMedia
import com.wetrace.app.data.remote.RemoteMediaUploader
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * 导出（HTML / SVG / PNG / Excel）共用的媒体读取与缓存：
 * - 内置小黄脸表情映射与 PNG 字节 / 地址；
 * - 图片缩略图、视频封面、表情包首帧的地址与原始字节；
 * - 语音 / 视频原文件（Excel 远程链接用）。
 * 所有字节都通过 [MediaRepository] 只读获取（真机为 root 内存直读，不落盘、不修改微信目录）。
 *
 * 配置了媒体服务器（[remote]）时，供 HTML / SVG 引用的媒体先上传并返回远程 URL；
 * 上传失败或未配置服务器时回退为 data URI 内嵌。
 */
class ExportMediaStore(
    private val media: MediaRepository?,
    private val remote: RemoteMediaUploader? = null,
) {
    private var catalogLoaded = false
    private var catalog: EmojiCatalog? = null
    private val emojiUris = HashMap<String, String?>()
    private val imageUris = HashMap<String, String?>()
    private val videoUris = HashMap<String, String?>()
    private val stickerUris = HashMap<String, String?>()
    private val voiceRemoteUrls = HashMap<String, String?>()
    private val voiceUris = HashMap<String, String?>()
    private val videoFileUrls = HashMap<String, String?>()
    private val fileRemoteUrls = HashMap<String, String?>()
    private val fileUris = HashMap<String, String?>()

    suspend fun catalog(): EmojiCatalog? {
        if (!catalogLoaded) {
            catalog = runCatching { media?.emojiCatalog() }.getOrNull()
            catalogLoaded = true
        }
        return catalog
    }

    /** 把文本拆成文本 / 内置表情片段；没有表情映射或文本为空时返回单个文本片段。 */
    suspend fun segments(text: String): List<EmojiSegment> {
        val current = catalog() ?: return listOf(EmojiSegment.Text(text))
        return current.split(text)
    }

    suspend fun emojiPngBytes(ref: EmojiRef): ByteArray? =
        runCatching { media?.emojiPngBytes(ref) }.getOrNull()

    /** 内置表情地址：远程 URL 或 data URI。 */
    suspend fun emojiUri(ref: EmojiRef): String? {
        if (emojiUris.containsKey(ref.key)) return emojiUris[ref.key]
        val bytes = emojiPngBytes(ref)
        val uri = bytes?.let {
            uploadOrDataUri(
                key = "emoji:${ref.key}",
                bytes = it,
                kind = "emoji",
                name = "emoji_${ref.source.name.lowercase(Locale.US)}_${ref.fileName.substringBeforeLast('.')}.png",
                mimeHint = "image/png",
            )
        }
        emojiUris[ref.key] = uri
        return uri
    }

    /** 图片消息（或应用消息缩略图）的缩略图字节。 */
    suspend fun imageBytes(hash: String?): ByteArray? {
        val key = hash?.trim().orEmpty()
        if (key.isEmpty()) return null
        return runCatching { media?.imageThumbBytes(key) }.getOrNull()
    }

    /** 图片消息缩略图地址：远程 URL 或 data URI。 */
    suspend fun imageUri(hash: String?): String? {
        val key = hash?.trim().orEmpty()
        if (key.isEmpty()) return null
        if (imageUris.containsKey(key)) return imageUris[key]
        val bytes = imageBytes(key)
        val uri = bytes?.let {
            val mime = detectImageMime(it)
            uploadOrDataUri(
                key = "image:$key",
                bytes = it,
                kind = "image",
                name = "image_${key.take(16)}${extensionForMime(mime)}",
                mimeHint = mime,
            )
        }
        imageUris[key] = uri
        return uri
    }

    /** 视频封面的字节。 */
    suspend fun videoCoverBytes(fileName: String?): ByteArray? {
        val key = fileName?.trim().orEmpty()
        if (key.isEmpty()) return null
        return runCatching { media?.videoThumbBytes(key) }.getOrNull()
    }

    /** 视频封面地址：远程 URL 或 data URI。 */
    suspend fun videoUri(fileName: String?): String? {
        val key = fileName?.trim().orEmpty()
        if (key.isEmpty()) return null
        if (videoUris.containsKey(key)) return videoUris[key]
        val bytes = videoCoverBytes(key)
        val uri = bytes?.let {
            val mime = detectImageMime(it)
            uploadOrDataUri(
                key = "video:$key",
                bytes = it,
                kind = "video",
                name = "video_${RemoteMediaUploader.md5Hex(key).take(12)}${extensionForMime(mime)}",
                mimeHint = mime,
            )
        }
        videoUris[key] = uri
        return uri
    }

    /** 表情包（type 47 与 appmsg type=8）可显示的字节：明文 GIF/PNG 直接使用，WXGF 动画取首帧压缩为 PNG。 */
    suspend fun stickerBytes(md5: String?, remoteUrls: List<String> = emptyList()): ByteArray? {
        val key = md5?.trim().orEmpty()
        if (key.isEmpty()) return null
        val sticker = runCatching { media?.stickerMedia(key, remoteUrls) }.getOrNull()
        return when (sticker) {
            is StickerMedia.Plain -> sticker.bytes
            is StickerMedia.Frames -> sticker.frames.firstOrNull()?.let { frame ->
                runCatching {
                    ByteArrayOutputStream().use { out ->
                        frame.compress(Bitmap.CompressFormat.PNG, 100, out)
                        out.toByteArray()
                    }
                }.getOrNull()
            }
            null -> null
        }
    }

    /** 表情包地址：远程 URL 或 data URI。 */
    suspend fun stickerUri(md5: String?, remoteUrls: List<String> = emptyList()): String? {
        val key = md5?.trim().orEmpty()
        if (key.isEmpty()) return null
        if (stickerUris.containsKey(key)) return stickerUris[key]
        val bytes = stickerBytes(key, remoteUrls)
        val uri = bytes?.let {
            val mime = detectImageMime(it)
            uploadOrDataUri(
                key = "sticker:$key",
                bytes = it,
                kind = "sticker",
                name = "sticker_${key.take(16)}${extensionForMime(mime)}",
                mimeHint = mime,
            )
        }
        stickerUris[key] = uri
        return uri
    }

    /** 语音原始字节（AMR / SILK 等；用于无法解码或未配置服务器时的内嵌回退）。 */
    suspend fun voiceBytes(fileName: String?): ByteArray? {
        val key = fileName?.trim().orEmpty()
        if (key.isEmpty()) return null
        return runCatching { media?.voiceRawBytes(key) }.getOrNull()
    }

    /**
     * 上传语音文件并返回远程地址（Excel 超链接与 HTML/SVG 播放共用）：
     * SILK 语音先通过 [MediaRepository.playableVoiceTempFile] 解码为 24 kHz WAV，再流式上传，浏览器可直接播放；
     * 未配置服务器或上传失败时返回 null。
     */
    suspend fun uploadVoice(fileName: String?): String? {
        val key = fileName?.trim().orEmpty()
        if (key.isEmpty()) return null
        if (voiceRemoteUrls.containsKey(key)) return voiceRemoteUrls[key]
        val uploader = remote
        val url = if (uploader == null) {
            null
        } else if (uploader.isAttempted("voice:$key")) {
            uploader.cachedUrl("voice:$key")
        } else {
            val temp = runCatching { media?.playableVoiceTempFile(key) }.getOrNull()
            if (temp != null) {
                try {
                    val isWav = temp.extension.equals("wav", ignoreCase = true)
                    val mime = if (isWav) "audio/wav" else "audio/amr"
                    uploader.uploadFile(
                        key = "voice:$key",
                        file = temp,
                        kind = "voice",
                        name = "voice_${RemoteMediaUploader.md5Hex(key).take(12)}${extensionForMime(mime)}",
                        mimeHint = mime,
                    )
                } finally {
                    temp.delete()
                }
            } else {
                null
            }
        }
        voiceRemoteUrls[key] = url
        return url
    }

    /**
     * 语音播放地址：优先远程 URL（WAV / AMR），未配置服务器或上传失败时回退为内嵌 data URI，
     * 保证导出的 HTML 中 `<audio>` 始终可以播放（超长语音除外）。
     */
    suspend fun voiceUri(fileName: String?): String? {
        val key = fileName?.trim().orEmpty()
        if (key.isEmpty()) return null
        if (voiceUris.containsKey(key)) return voiceUris[key]
        val remoteUrl = uploadVoice(key)
        val uri = remoteUrl ?: run {
            val temp = runCatching { media?.playableVoiceTempFile(key) }.getOrNull()
            val embedded = if (temp != null) {
                try {
                    if (temp.length() in 1..VOICE_DATA_LIMIT) {
                        val mime = if (temp.extension.equals("wav", ignoreCase = true)) "audio/wav" else "audio/amr"
                        toDataUri(temp.readBytes(), mime)
                    } else {
                        null
                    }
                } catch (_: Throwable) {
                    null
                } finally {
                    temp.delete()
                }
            } else {
                null
            }
            embedded ?: voiceBytes(key)?.takeIf { it.size <= VOICE_DATA_LIMIT.toInt() }?.let { bytes ->
                detectAudioMime(bytes)?.let { toDataUri(bytes, it) }
            }
        }
        voiceUris[key] = uri
        return uri
    }

    /** 视频原始字节（仅用于兼容旧调用；正式上传已改为流式读取临时文件）。 */
    suspend fun videoFileBytes(fileName: String?): ByteArray? {
        val key = fileName?.trim().orEmpty()
        if (key.isEmpty()) return null
        return runCatching { media?.videoRawBytes(key) }.getOrNull()
    }

    /**
     * 流式上传视频原文件并返回远程播放地址（HTML `<video>` / SVG 播放器 / Excel 超链接共用）；
     * 未配置服务器或找不到视频原文件时返回 null。支持最大 1 GB，不整块读入内存。
     */
    suspend fun uploadVideoFile(fileName: String?): String? {
        val key = fileName?.trim().orEmpty()
        if (key.isEmpty()) return null
        if (videoFileUrls.containsKey(key)) return videoFileUrls[key]
        val uploader = remote
        val url = if (uploader == null) {
            null
        } else if (uploader.isAttempted("video-file:$key")) {
            uploader.cachedUrl("video-file:$key")
        } else {
            val temp = runCatching { media?.videoTempForUpload(key) }.getOrNull()
            if (temp != null) {
                try {
                    uploader.uploadFile(
                        key = "video-file:$key",
                        file = temp,
                        kind = "video-file",
                        name = "video_${RemoteMediaUploader.md5Hex(key).take(12)}.mp4",
                        mimeHint = "video/mp4",
                    )
                } finally {
                    temp.delete()
                }
            } else {
                null
            }
        }
        videoFileUrls[key] = url
        return url
    }

    /**
     * 上传文件消息附件（type 49 appType 6）并返回远程地址，供 HTML / SVG 打开或预览；
     * 未配置服务器或本机找不到该文件时返回 null。
     */
    suspend fun uploadFileAttachment(title: String?): String? {
        val key = title?.trim().orEmpty()
        if (key.isEmpty()) return null
        if (fileRemoteUrls.containsKey(key)) return fileRemoteUrls[key]
        val uploader = remote
        val url = if (uploader == null) {
            null
        } else if (uploader.isAttempted("file:$key")) {
            uploader.cachedUrl("file:$key")
        } else {
            val temp = runCatching { media?.attachmentTempForUpload(key) }.getOrNull()
            if (temp != null) {
                try {
                    uploader.uploadFile(
                        key = "file:$key",
                        file = temp,
                        kind = "file",
                        name = key,
                        mimeHint = mimeForFileName(key),
                    )
                } finally {
                    temp.delete()
                }
            } else {
                null
            }
        }
        fileRemoteUrls[key] = url
        return url
    }

    /**
     * 文件消息的可打开地址：优先远程 URL；未配置服务器（或上传失败）且文件较小时回退为 data URI，
     * 让导出的 HTML 在离线状态下也能打开/下载该文件。
     */
    suspend fun fileUri(title: String?): String? {
        val key = title?.trim().orEmpty()
        if (key.isEmpty()) return null
        if (fileUris.containsKey(key)) return fileUris[key]
        var uri = uploadFileAttachment(key)
        if (uri == null) {
            val temp = runCatching { media?.attachmentTempForUpload(key) }.getOrNull()
            if (temp != null) {
                try {
                    if (temp.length() in 1..FILE_DATA_LIMIT) {
                        uri = toDataUri(temp.readBytes(), mimeForFileName(key))
                    }
                } catch (_: Throwable) {
                    // 回退失败时仅显示文件卡片
                } finally {
                    temp.delete()
                }
            }
        }
        fileUris[key] = uri
        return uri
    }

    private suspend fun uploadOrDataUri(key: String, bytes: ByteArray, kind: String, name: String, mimeHint: String): String? {
        if (bytes.isEmpty()) return null
        val uploaded = remote?.upload(key = key, bytes = bytes, kind = kind, name = name, mimeHint = mimeHint)
        return uploaded ?: toDataUri(bytes)
    }

    companion object {
        private const val VOICE_DATA_LIMIT = 4L * 1024 * 1024
        private const val FILE_DATA_LIMIT = 4L * 1024 * 1024

        fun toDataUri(bytes: ByteArray): String? = toDataUri(bytes, detectImageMime(bytes))

        fun toDataUri(bytes: ByteArray, mime: String): String? {
            if (bytes.isEmpty()) return null
            return "data:$mime;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
        }

        /** 按文件名推断常见文件类型（用于上传 Content-Type 与内嵌 data URI）。 */
        fun mimeForFileName(name: String): String {
            val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
            return when (ext) {
                "pdf" -> "application/pdf"
                "doc" -> "application/msword"
                "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                "xls" -> "application/vnd.ms-excel"
                "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                "ppt" -> "application/vnd.ms-powerpoint"
                "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                "zip" -> "application/zip"
                "rar" -> "application/vnd.rar"
                "7z" -> "application/x-7z-compressed"
                "apk" -> "application/vnd.android.package-archive"
                "txt", "md", "csv", "log", "json", "xml" -> "text/plain"
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "gif" -> "image/gif"
                "webp" -> "image/webp"
                "mp3" -> "audio/mpeg"
                "m4a" -> "audio/mp4"
                "wav" -> "audio/wav"
                "amr" -> "audio/amr"
                "mp4" -> "video/mp4"
                "mov" -> "video/quicktime"
                else -> "application/octet-stream"
            }
        }

        fun detectImageMime(bytes: ByteArray): String {
            if (bytes.size >= 8 &&
                bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
            ) {
                return "image/png"
            }
            if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) {
                return "image/jpeg"
            }
            if (bytes.size >= 4 &&
                bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte()
            ) {
                return "image/gif"
            }
            if (bytes.size >= 12 &&
                bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() &&
                bytes[8] == 0x57.toByte() && bytes[9] == 0x45.toByte() &&
                bytes[10] == 0x42.toByte() && bytes[11] == 0x50.toByte()
            ) {
                return "image/webp"
            }
            return "image/png"
        }

        /** 通过魔数识别语音文件类型（微信语音为 SILK v3 或旧版 AMR，演示数据为 MP3）。 */
        fun detectAudioMime(bytes: ByteArray): String? {
            if (bytes.isEmpty()) return null
            fun startsWith(prefix: ByteArray, offset: Int = 0): Boolean {
                if (bytes.size < offset + prefix.size) return false
                for (i in prefix.indices) {
                    if (bytes[offset + i] != prefix[i]) return false
                }
                return true
            }
            val amr = "#!AMR".toByteArray(Charsets.US_ASCII)
            if (startsWith(amr)) return "audio/amr"
            val silk = "#!SILK_V3".toByteArray(Charsets.US_ASCII)
            if (startsWith(silk) || (bytes[0] == 0x02.toByte() && startsWith(silk, 1))) return "audio/silk"
            val id3 = "ID3".toByteArray(Charsets.US_ASCII)
            if (startsWith(id3)) return "audio/mpeg"
            if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && (bytes[1].toInt() and 0xE0) == 0xE0) return "audio/mpeg"
            if (bytes.size >= 12 && startsWith("RIFF".toByteArray(Charsets.US_ASCII)) &&
                startsWith("WAVE".toByteArray(Charsets.US_ASCII), 8)
            ) {
                return "audio/wav"
            }
            if (startsWith("OggS".toByteArray(Charsets.US_ASCII))) return "audio/ogg"
            if (bytes.size >= 12 && startsWith("ftyp".toByteArray(Charsets.US_ASCII), 4)) {
                val brand = String(bytes, 8, 4, Charsets.US_ASCII)
                if (brand == "M4A " || brand == "M4B ") return "audio/mp4"
            }
            return null
        }

        fun extensionForMime(mime: String): String = when (mime) {
            "image/png" -> ".png"
            "image/jpeg" -> ".jpg"
            "image/gif" -> ".gif"
            "image/webp" -> ".webp"
            "image/bmp" -> ".bmp"
            "audio/amr" -> ".amr"
            "audio/silk" -> ".silk"
            "audio/mpeg" -> ".mp3"
            "audio/wav", "audio/x-wav" -> ".wav"
            "audio/ogg" -> ".ogg"
            "audio/mp4" -> ".m4a"
            "video/mp4" -> ".mp4"
            "video/webm" -> ".webm"
            "video/quicktime" -> ".mov"
            else -> ".bin"
        }
    }
}
