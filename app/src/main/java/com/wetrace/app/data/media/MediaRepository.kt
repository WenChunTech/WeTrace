package com.wetrace.app.data.media

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Environment
import android.util.Base64
import android.util.LruCache
import com.wetrace.app.data.model.ArchiveInfo
import com.wetrace.app.data.source.RootShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import xyz.xxin.silkdecoder.SilkDecoder
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** 表情资源：明文图片字节（PNG/GIF/JPEG/WebP）或已解码的帧序列。 */
sealed interface StickerMedia {
    data class Plain(val bytes: ByteArray) : StickerMedia
    data class Frames(val frames: List<Bitmap>, val frameDurationMs: Int = 100) : StickerMedia
}

/**
 * 以“直接读取”的方式访问微信账号目录中的头像、图片、语音、视频与表情：
 * - 真机通过 `su -c cat` 把文件字节直接读入应用内存并缓存，不在应用缓存目录复制原文件；
 * - 调试演示库则从 `assets/demo/media` 读取同名文件；
 * - 微信目录只读，从不写入、修改权限或改动任何原始数据；
 * - 语音 / 视频因 Android MediaPlayer / VideoView 只能按文件路径播放，仅在播放期间写入
 *   `cacheDir/playback` 临时文件，播放结束立即删除。
 */
class MediaRepository(
    private val context: Context,
    private val shell: RootShell,
) {
    private data class Source(val accountDir: String, val isDemo: Boolean)

    @Volatile
    private var source: Source? = null

    @Volatile
    private var emojiKey: String? = null

    @Volatile
    private var catalog: EmojiCatalog? = null
    private val catalogMutex = Mutex()
    private val stickerMutex = Mutex()
    private val emojiMutex = Mutex()
    private val playbackDir = File(context.cacheDir, "playback")
    /** 微信 CDN 按需下载的表情缓存（仅当微信 emoji 目录中不存在该表情时使用，不修改微信目录）。 */
    private val stickerDownloadDir = File(context.cacheDir, "stickers")

    private val bytesCache = object : LruCache<String, ByteArray>(BYTES_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size.coerceAtMost(Int.MAX_VALUE)
    }
    private val stickerCache = object : LruCache<String, StickerMedia>(STICKER_CACHE_BYTES) {
        override fun sizeOf(key: String, value: StickerMedia): Int = when (value) {
            is StickerMedia.Plain -> value.bytes.size
            is StickerMedia.Frames -> value.frames.sumOf { it.byteCount }.coerceAtLeast(1)
        }
    }
    private val emojiBitmapCache = object : LruCache<String, Bitmap>(EMOJI_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount.coerceAtLeast(1)
    }
    private val emojiPngCache = ConcurrentHashMap<String, ByteArray>()

    /** 表情加载失败的时间戳；超过 [EMOJI_RETRY_MS] 后允许重试（避免瞬时解码失败被永久缓存）。 */
    private val emojiFailedAt = ConcurrentHashMap<String, Long>()

    /** 最近一次确认“本机没有该表情文件”的时间，短时间内避免重复启动 su 探测。 */
    private val stickerMissAt = ConcurrentHashMap<String, Long>()

    init {
        cleanupPlaybackDir()
    }

    fun bind(info: ArchiveInfo?) {
        source = if (info == null) {
            null
        } else {
            Source(accountDir = info.resolvedAccountDir.trimEnd('/'), isDemo = info.isDemo)
        }
        catalog = null
        stickerMissAt.clear()
        emojiFailedAt.clear()
        emojiPngCache.clear()
        bytesCache.evictAll()
        stickerCache.evictAll()
        emojiBitmapCache.evictAll()
        cleanupPlaybackDir()
    }

    /** 绑定表情解密口令（`EmojiInfo.catalog = 153` 的 md5，取前 16 位 ASCII 作为 AES-128 密钥）。 */
    fun bindEmojiKey(key: String?) {
        val next = key?.trim()?.takeIf { it.length >= 16 }
        if (next != emojiKey) {
            emojiFailedAt.clear()
            emojiBitmapCache.evictAll()
            emojiPngCache.clear()
        }
        emojiKey = next
    }

    fun isBound(): Boolean = source != null

    // ---------------------------------------------------------------- 头像

    /**
     * 头像字节（微信 8.0.80 实测存在多套布局）：
     * 1. 新版：`avatar/<md5前2>/<md5第3-4位>/<md5(username)>/small_<hash>`（当前头像，优先）；
     * 2. 旧版：`avatar/<md5前2>/<md5第3-4位>/user_<md5(username)>.png|jpg`；
     * 3. 新版历史高清：`avatar/<md5前2>/<md5第3-4位>/<md5(username)>/hd_<hash>`（仅兜底）。
     */
    suspend fun avatarBytes(username: String?): ByteArray? {
        val name = username?.trim().orEmpty()
        if (name.isEmpty()) return null
        val md5 = md5Hex(name)
        return cachedBytes("avatar:$md5", 1) {
            val current = source ?: return@cachedBytes null
            if (current.isDemo) {
                readDemoAsset("avatar/$md5.png")
            } else {
                readDevicePatterns(avatarPatterns(current.accountDir, md5))
            }
        }
    }

    /** 批量预取头像：一次 su 调用把多个头像以 base64 读入内存，减少会话列表滚动时的等待。 */
    suspend fun prefetchAvatars(usernames: List<String>) {
        val current = source ?: return
        val missing = usernames.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { md5Hex(it) }
            .distinct()
            .filter { md5 -> bytesCache.get("avatar:$md5")?.isNotEmpty() != true }
            .take(MAX_AVATAR_BATCH)
            .toList()
        if (missing.isEmpty()) return

        if (current.isDemo) {
            for (md5 in missing) {
                if (bytesCache.get("avatar:$md5")?.isNotEmpty() == true) continue
                readDemoAsset("avatar/$md5.png")?.let { bytesCache.put("avatar:$md5", it) }
            }
            return
        }
        val base = current.accountDir
        if (base.isEmpty()) return
        val script = StringBuilder()
        for (md5 in missing) {
            script.append("for S in ").append(avatarPatterns(base, md5).joinToString(" ")).append("; do ")
                .append("if [ -f \"\$S\" ] && [ -s \"\$S\" ]; then echo \"@@AV:$md5\"; base64 \"\$S\"; break; fi; done\n")
        }
        script.append("exit 0\n")
        val result = shell.exec(script.toString(), timeoutSeconds = 90)
        if (!result.success) return
        decodeBase64Blocks(result.stdout, "@@AV:") { md5, bytes ->
            if (bytes.isNotEmpty()) bytesCache.put("avatar:$md5", bytes)
        }
    }

    private fun avatarPatterns(base: String, md5: String): List<String> {
        val dir = "$base/avatar/${md5.substring(0, 2)}/${md5.substring(2, 4)}"
        return listOf(
            RootShell.quote("$dir/$md5") + "/small_*",
            RootShell.quote("$dir/user_$md5.png"),
            RootShell.quote("$dir/user_$md5.jpg"),
            RootShell.quote("$dir/$md5") + "/hd_*",
        )
    }

    // ---------------------------------------------------------------- 图片

    /** 图片原图：`image2/<h2>/<h4>/<hash>.jpg|png|...`。 */
    suspend fun imageOriginalBytes(hash: String?): ByteArray? {
        val h = validHash(hash) ?: return null
        return cachedBytes("image:orig:$h", 32) {
            val current = source ?: return@cachedBytes null
            if (current.isDemo) {
                readDemoAsset("image/orig_$h")
            } else {
                val base = current.accountDir
                if (base.isEmpty()) return@cachedBytes null
                val dir = "$base/image2/${h.substring(0, 2)}/${h.substring(2, 4)}"
                readDevicePatterns(
                    listOf("$dir/$h.jpg", "$dir/$h.png", "$dir/$h.jpeg", "$dir/$h.webp").map(RootShell::quote),
                )
            }
        }
    }

    /** 图片缩略图：`image2/<h2>/<h4>/th_<hash>hd` 优先，其次 `th_<hash>`。 */
    suspend fun imageThumbBytes(hash: String?): ByteArray? {
        val h = validHash(hash) ?: return null
        return cachedBytes("image:thumb:$h", 16) {
            val current = source ?: return@cachedBytes null
            if (current.isDemo) {
                readDemoAsset("image/thumb_$h")
            } else {
                val base = current.accountDir
                if (base.isEmpty()) return@cachedBytes null
                val dir = "$base/image2/${h.substring(0, 2)}/${h.substring(2, 4)}"
                readDevicePatterns(listOf(RootShell.quote("$dir/th_${h}hd"), RootShell.quote("$dir/th_$h")))
            }
        }
    }

    /** 应用消息（小程序/链接/文件等）缩略图，复用图片缩略图目录。 */
    suspend fun appThumbBytes(hash: String?): ByteArray? = imageThumbBytes(hash)

    // ---------------------------------------------------------------- 语音

    /** 语音原始字节：`voice2/<md5前2>/<md5第3-4位>/msg_<imgPath>.amr`，md5 对 imgPath 计算。 */
    suspend fun voiceRawBytes(fileName: String?): ByteArray? {
        val name = safeFileName(fileName) ?: return null
        val md5 = md5Hex(name)
        return cachedBytes("voice:$md5", 16) {
            val current = source ?: return@cachedBytes null
            if (current.isDemo) {
                readDemoAsset("voice/$md5.amr")
            } else {
                val base = current.accountDir
                if (base.isEmpty()) return@cachedBytes null
                val dir = "$base/voice2/${md5.substring(0, 2)}/${md5.substring(2, 4)}"
                readDevicePatterns(listOf(RootShell.quote("$dir/msg_$name.amr"), RootShell.quote("$dir/msg_$name")))
            }
        }
    }

    /**
     * 为 MediaPlayer 准备可播放的语音临时文件：
     * 新版微信语音是 SILK v3 编码，先在临时文件中解码为 24kHz WAV；旧版 AMR / 演示 MP3 直接写入临时文件。
     * 调用方（[com.wetrace.app.ui.chat.VoicePlaybackController]）在播放结束后必须删除返回的文件。
     */
    suspend fun playableVoiceTempFile(fileName: String?): File? {
        val raw = voiceRawBytes(fileName) ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                playbackDir.mkdirs()
                val token = UUID.randomUUID().toString().take(12)
                if (!isSilkBytes(raw)) {
                    val out = File(playbackDir, "voice_$token.amr")
                    out.writeBytes(raw)
                    return@runCatching out.takeIf { it.isFile && it.length() > 0 }
                }
                val input = File(playbackDir, "silk_in_$token.silk")
                val output = File(playbackDir, "voice_$token.wav")
                try {
                    input.writeBytes(raw)
                    val ok = SilkDecoder.decodeToWav(input.absolutePath, output.absolutePath, SILK_SAMPLE_RATE)
                    if (ok && output.isFile && output.length() > WAV_HEADER_BYTES) output else null
                } finally {
                    input.delete()
                    if (output.isFile && output.length() <= WAV_HEADER_BYTES) output.delete()
                }
            }.getOrNull()
        }
    }

    private fun isSilkBytes(data: ByteArray): Boolean {
        if (data.size < 10) return false
        val silk = "#!SILK_V3"
        val offset = if (data[0] == 0x23.toByte()) 0 else 1
        if (data.size < offset + silk.length) return false
        return silk.indices.all { data[offset + it] == silk[it].code.toByte() }
    }

    // ---------------------------------------------------------------- 视频

    /** 视频文件字节：`video/<imgPath>.mp4` 或 `video/<imgPath>origin.mp4`；小于 256 字节的占位文件视为未下载。 */
    suspend fun videoRawBytes(fileName: String?): ByteArray? {
        val name = safeFileName(fileName) ?: return null
        val md5 = md5Hex(name)
        return cachedBytes("video:$md5", 256) {
            val current = source ?: return@cachedBytes null
            if (current.isDemo) {
                readDemoAsset("video/$md5.mp4")
            } else {
                val base = current.accountDir
                if (base.isEmpty()) return@cachedBytes null
                readDevicePatterns(videoNameVariants(name).map { RootShell.quote("$base/video/$it.mp4") })
            }
        }
    }

    /** 视频封面：`video/<imgPath>.jpg`。 */
    suspend fun videoThumbBytes(fileName: String?): ByteArray? {
        val name = safeFileName(fileName) ?: return null
        val md5 = md5Hex(name)
        return cachedBytes("video:thumb:$md5", 32) {
            val current = source ?: return@cachedBytes null
            if (current.isDemo) {
                readDemoAsset("video/$md5.jpg")
            } else {
                val base = current.accountDir
                if (base.isEmpty()) return@cachedBytes null
                readDevicePatterns(videoNameVariants(name).map { RootShell.quote("$base/video/$it.jpg") })
            }
        }
    }

    /**
     * 视频播放临时文件：VideoView 需要可随机访问的文件路径，因此仅在播放期间把字节写入
     * `cacheDir/playback`，调用方在退出播放器时必须删除该文件。
     */
    suspend fun videoTempFile(fileName: String?): File? {
        val bytes = videoRawBytes(fileName) ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                playbackDir.mkdirs()
                val out = File(playbackDir, "video_${UUID.randomUUID().toString().take(12)}.mp4")
                out.writeBytes(bytes)
                out.takeIf { it.isFile && it.length() > 0 }
            }.getOrNull()
        }
    }

    /** videoinfo2.filename 可能带 `origin` 后缀，而磁盘上的文件可能带或不带该后缀，统一展开尝试。 */
    private fun videoNameVariants(name: String): List<String> {
        val base = name.removeSuffix(".mp4").removeSuffix(".jpg")
        val variants = LinkedHashSet<String>()
        variants += base
        if (base.endsWith("origin")) {
            variants += base.removeSuffix("origin")
        } else {
            variants += "${base}origin"
        }
        return variants.toList()
    }

    /**
     * 把微信视频原文件流式复制到应用缓存临时文件（支持最大 1 GB，不整块读入内存），
     * 供导出时上传到媒体服务器；调用方在上传结束后必须删除返回的文件。
     */
    suspend fun videoTempForUpload(fileName: String?): File? {
        val name = safeFileName(fileName) ?: return null
        val current = source ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                playbackDir.mkdirs()
                val out = File(playbackDir, "upload_video_${UUID.randomUUID().toString().take(12)}.mp4")
                val ok = if (current.isDemo) {
                    val bytes = readDemoAsset("video/${md5Hex(name)}.mp4")
                    if (bytes != null && bytes.size >= 256) {
                        out.writeBytes(bytes)
                        true
                    } else {
                        false
                    }
                } else {
                    val base = current.accountDir
                    if (base.isEmpty()) {
                        false
                    } else {
                        val patterns = videoNameVariants(name).map { RootShell.quote("$base/video/$it.mp4") }
                        val script = buildString {
                            append("for S in")
                            patterns.forEach { append(' ').append(it) }
                            append("; do if [ -f \"\$S\" ] && [ -s \"\$S\" ]; then cat \"\$S\"; exit 0; fi; done; exit 3\n")
                        }
                        shell.streamToFile(script, out, timeoutSeconds = 900, maxBytes = MAX_UPLOAD_BYTES)
                    }
                }
                if (ok && out.isFile && out.length() >= 256) out else {
                    out.delete()
                    null
                }
            }.getOrNull()
        }
    }

    /**
     * 文件消息（type 49 appType 6）附件：在微信常见下载目录中按文件名查找并流式复制到临时文件；
     * 调用方上传结束后必须删除返回的文件。找不到时返回 null。
     */
    suspend fun attachmentTempForUpload(title: String?): File? {
        val raw = title?.trim().orEmpty()
        if (raw.isEmpty() || raw.length > 160 || ".." in raw || raw.contains('/') || raw.contains('\\')) return null
        val current = source ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                playbackDir.mkdirs()
                val out = File(playbackDir, "upload_file_${UUID.randomUUID().toString().take(12)}.bin")
                val ok = if (current.isDemo) {
                    val bytes = readDemoAsset("file/$raw")
                    if (bytes != null) {
                        out.writeBytes(bytes)
                        true
                    } else {
                        false
                    }
                } else {
                    val quoted = RootShell.quote(raw)
                    // 通过 root 在设备共享存储中查找微信附件；用系统共享存储根目录拼接，避免硬编码 /sdcard。
                    val storageRoot = Environment.getExternalStorageDirectory().absolutePath
                    val dirs = listOf(
                        "$storageRoot/Download/WeiXin",
                        "$storageRoot/Android/data/com.tencent.mm/MicroMsg/Download",
                        "$storageRoot/tencent/MicroMsg/Download",
                        "$storageRoot/Download",
                        "${current.accountDir}/Download",
                        "${current.accountDir}/attachment",
                    ).filter { it.isNotBlank() }
                    val script = buildString {
                        append("for D in")
                        dirs.forEach { append(' ').append(RootShell.quote(it)) }
                        append("; do if [ -f \"\$D\"/").append(quoted).append(" ] && [ -s \"\$D\"/").append(quoted)
                            .append(" ]; then cat \"\$D\"/").append(quoted).append("; exit 0; fi; done\n")
                        append("for D in '/sdcard/Download/WeiXin' '/sdcard/Android/data/com.tencent.mm/MicroMsg/Download' '/sdcard/Download'; do ")
                        append("F=\$(find \"\$D\" -maxdepth 2 -type f -name ").append(quoted).append(" 2>/dev/null | head -n 1); ")
                        append("if [ -n \"\$F\" ]; then cat \"\$F\"; exit 0; fi; done; exit 3\n")
                    }
                    shell.streamToFile(script, out, timeoutSeconds = 900, maxBytes = MAX_UPLOAD_BYTES)
                }
                if (ok && out.isFile && out.length() > 0) out else {
                    out.delete()
                    null
                }
            }.getOrNull()
        }
    }

    // ---------------------------------------------------------------- 表情包（type 47）

    /**
     * 表情包资源（可直接显示）：
     * - 明文 GIF / PNG / JPEG / WebP 直接返回字节（GIF 由 ImageDecoder 从内存播放动画）；
     * - 微信加密的 WXGF 文件先解密前 1024 字节，再用 [WxgfDecoder] 解码为帧序列（保存在内存 LRU 缓存）。
     */
    suspend fun stickerMedia(md5Raw: String?, remoteUrls: List<String> = emptyList()): StickerMedia? {
        val md5 = validHash(md5Raw) ?: return null
        stickerCache.get(md5)?.let { return it }
        val raw = rawStickerBytes(md5, remoteUrls) ?: return null
        if (raw.size < 16) return null
        if (EmojiCrypto.isPlainImage(raw)) {
            val media = StickerMedia.Plain(raw)
            stickerCache.put(md5, media)
            return media
        }
        val decrypted = EmojiCrypto.decrypt(raw, emojiKey) ?: return null
        if (EmojiCrypto.isPlainImage(decrypted)) {
            val media = StickerMedia.Plain(decrypted)
            stickerCache.put(md5, media)
            return media
        }
        if (!EmojiCrypto.isWxgf(decrypted)) return null
        val result = WxgfDecoder.decode(decrypted) ?: return null
        if (result.frames.isEmpty()) return null
        val media = StickerMedia.Frames(result.frames, result.frameDurationMs)
        stickerCache.put(md5, media)
        return media
    }

    /** 原始表情字节（可能是加密的 WXGF，也可能是明文 GIF/PNG）。 */
    private suspend fun rawStickerBytes(md5: String, remoteUrls: List<String> = emptyList()): ByteArray? {
        val key = "sticker:$md5"
        bytesCache.get(key)?.let { if (it.size >= 16) return it }
        val lastMiss = stickerMissAt[md5]
        if (lastMiss != null && System.currentTimeMillis() - lastMiss < STICKER_RECHECK_MS) return null
        return stickerMutex.withLock {
            bytesCache.get(key)?.let { if (it.size >= 16) return@withLock it }
            val current = source
            val local = when {
                current == null -> null
                current.isDemo -> readDemoAsset("emoji/$md5.bin")
                else -> readDevicePatterns(stickerPatterns(current.accountDir, md5))
            }
            // 微信 emoji 目录里没有该表情（例如 appmsg type=8 的商店表情未下载到本机）时，
            // 按消息里携带的微信 CDN 地址下载到应用私有缓存，不改动微信目录。
            val data = local?.takeIf { it.size >= 16 } ?: downloadSticker(md5, remoteUrls)
            if (data != null && data.size >= 16) {
                bytesCache.put(key, data)
                stickerMissAt.remove(md5)
                data
            } else {
                stickerMissAt[md5] = System.currentTimeMillis()
                null
            }
        }
    }

    /** 从微信 CDN 下载表情（优先 `m=<md5>` 的明文 GIF 地址），成功后缓存到应用 cacheDir。 */
    private suspend fun downloadSticker(md5: String, remoteUrls: List<String>): ByteArray? {
        val candidates = remoteUrls.filter { it.startsWith("http://") || it.startsWith("https://") }
        if (candidates.isEmpty()) return null
        val cacheFile = File(stickerDownloadDir, md5)
        if (cacheFile.isFile && cacheFile.length() >= 16) {
            val cached = runCatching { cacheFile.readBytes() }.getOrNull()
            if (cached != null && cached.size >= 16) return cached
        }
        val ordered = candidates.sortedBy { url ->
            when {
                url.contains("m=$md5", ignoreCase = true) -> 0
                url.contains("bizid=10222") -> 2
                else -> 1
            }
        }
        return withContext(Dispatchers.IO) {
            for (url in ordered) {
                val bytes = runCatching { httpGetBytes(url, MAX_STICKER_DOWNLOAD_BYTES) }.getOrNull() ?: continue
                if (bytes.size < 16) continue
                runCatching {
                    stickerDownloadDir.mkdirs()
                    val tmp = File(stickerDownloadDir, "$md5.tmp")
                    tmp.writeBytes(bytes)
                    if (!tmp.renameTo(cacheFile)) {
                        cacheFile.writeBytes(bytes)
                        tmp.delete()
                    }
                }
                return@withContext bytes
            }
            null
        }
    }

    private fun httpGetBytes(url: String, limit: Int): ByteArray {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) WeTrace")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) return ByteArray(0)
            val out = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (out.size() + read > limit) return ByteArray(0)
                    out.write(buffer, 0, read)
                }
            }
            return out.toByteArray()
        } finally {
            conn.disconnect()
        }
    }

    /** 批量预取表情原始文件：一次 su 调用把多个表情以 base64 读入内存，避免逐个启动 root 进程。 */
    suspend fun prefetchStickers(md5List: List<String>) {
        val current = source ?: return
        val missing = md5List.asSequence()
            .mapNotNull { validHash(it) }
            .distinct()
            .filter { md5 -> (bytesCache.get("sticker:$md5")?.size ?: 0) < 16 }
            .take(MAX_STICKER_BATCH)
            .toList()
        if (missing.isEmpty()) return

        if (current.isDemo) {
            for (md5 in missing) {
                val key = "sticker:$md5"
                if ((bytesCache.get(key)?.size ?: 0) >= 16) continue
                readDemoAsset("emoji/$md5.bin")?.let { bytesCache.put(key, it) }
            }
            return
        }
        val base = current.accountDir
        if (base.isEmpty()) return
        val script = StringBuilder()
        for (md5 in missing) {
            script.append("for S in ").append(stickerPatterns(base, md5).joinToString(" ")).append("; do ")
                .append("if [ -f \"\$S\" ] && [ -s \"\$S\" ]; then echo \"@@ST:$md5\"; base64 \"\$S\"; break; fi; done\n")
        }
        script.append("exit 0\n")
        val result = shell.exec(script.toString(), timeoutSeconds = 90)
        if (!result.success) return
        val received = HashSet<String>()
        decodeBase64Blocks(result.stdout, "@@ST:") { md5, bytes ->
            if (bytes.size >= 16) {
                bytesCache.put("sticker:$md5", bytes)
                received += md5
                stickerMissAt.remove(md5)
            }
        }
        val now = System.currentTimeMillis()
        for (md5 in missing) {
            if (md5 !in received) stickerMissAt[md5] = now
        }
    }

    /**
     * 表情候选路径：
     * 1. 顶层 `emoji/<md5>_gif`、`emoji/<md5>`；
     * 2. 表情包目录 `emoji/com.tencent.xin.emoticon.XXX/<md5>[_gif]` 与其他一级子目录 `emoji/<dir>/<md5>[_gif]`。
     * 通配符必须放在单引号之外才能被 shell 展开。
     */
    private fun stickerPatterns(base: String, md5: String): List<String> {
        val emojiDir = "$base/emoji"
        return listOf(
            RootShell.quote("$emojiDir/${md5}_gif"),
            RootShell.quote("$emojiDir/$md5"),
            RootShell.quote(emojiDir) + "/com.tencent.xin.emoticon.*/${md5}_gif",
            RootShell.quote(emojiDir) + "/com.tencent.xin.emoticon.*/$md5",
            RootShell.quote(emojiDir) + "/*/${md5}_gif",
            RootShell.quote(emojiDir) + "/*/$md5",
        )
    }

    // ---------------------------------------------------------------- 内置小黄脸表情

    /** 读取并缓存内置表情映射表（newemoji-config.xml + emoji-anim.xml）。 */
    suspend fun emojiCatalog(): EmojiCatalog? {
        catalog?.let { return it }
        return catalogMutex.withLock {
            catalog?.let { return@withLock it }
            val current = source ?: return@withLock null
            val built = if (current.isDemo) {
                val newXml = readTextAsset("demo/emoji_builtin/newemoji/newemoji-config.xml")
                val animXml = readTextAsset("demo/emoji_builtin/emoji-anim.xml")
                if (newXml == null && animXml == null) null else BuiltinEmojiCatalog.build(newXml, animXml)
            } else {
                val account = current.accountDir
                val publicDir = emojiPublicDir(account)
                val newXml = readDeviceText(
                    listOf("$publicDir/newemoji/newemoji-config.xml", "$account/emoji/newemoji/newemoji-config.xml"),
                )
                val animXml = readDeviceText(listOf("$publicDir/panel/emoji-anim.xml"))
                if (newXml == null && animXml == null) null else BuiltinEmojiCatalog.build(newXml, animXml)
            }
            catalog = built
            built
        }
    }

    private fun emojiRecentlyFailed(key: String): Boolean {
        val at = emojiFailedAt[key] ?: return false
        if (System.currentTimeMillis() - at < EMOJI_RETRY_MS) return true
        emojiFailedAt.remove(key, at)
        return false
    }

    /** 解码内置表情为位图（内存缓存，尺寸通常为 128×128）。 */
    suspend fun emojiBitmap(ref: EmojiRef): Bitmap? {
        emojiBitmapCache.get(ref.key)?.let { return it }
        if (emojiRecentlyFailed(ref.key)) return null
        return emojiMutex.withLock {
            emojiBitmapCache.get(ref.key)?.let { return@withLock it }
            if (emojiRecentlyFailed(ref.key)) return@withLock null
            val bytes = emojiAssetBytes(ref)
            val bitmap = if (bytes == null) {
                null
            } else if (ref.source == EmojiSource.NEWEMOJI) {
                withContext(Dispatchers.IO) {
                    runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
                }
            } else {
                WxgfDecoder.decode(bytes, maxFrames = 1)?.frames?.firstOrNull()
            }
            if (bitmap != null) {
                emojiBitmapCache.put(ref.key, bitmap)
                emojiFailedAt.remove(ref.key)
            } else {
                emojiFailedAt[ref.key] = System.currentTimeMillis()
            }
            bitmap
        }
    }

    /** 内置表情的 PNG 字节（供 HTML / SVG / PNG 导出内嵌）；新版表情直接返回原始 PNG。 */
    suspend fun emojiPngBytes(ref: EmojiRef): ByteArray? {
        emojiPngCache[ref.key]?.let { return it }
        if (ref.source == EmojiSource.NEWEMOJI) {
            val raw = emojiAssetBytes(ref) ?: return null
            emojiPngCache[ref.key] = raw
            return raw
        }
        val bitmap = emojiBitmap(ref) ?: return null
        val bytes = withContext(Dispatchers.IO) {
            runCatching {
                ByteArrayOutputStream().use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    out.toByteArray()
                }
            }.getOrNull()
        } ?: return null
        emojiPngCache[ref.key] = bytes
        return bytes
    }

    private suspend fun emojiAssetBytes(ref: EmojiRef): ByteArray? {
        val current = source ?: return null
        if (current.isDemo) {
            val path = when (ref.source) {
                EmojiSource.NEWEMOJI -> "demo/emoji_builtin/newemoji/${ref.fileName}"
                EmojiSource.ANIM -> "demo/emoji_builtin/emoji_anim/${ref.fileName}"
                EmojiSource.QQ -> "demo/emoji_builtin/qqemoji/${ref.fileName}"
            }
            return readAssetBytes(path)
        }
        val publicDir = emojiPublicDir(current.accountDir)
        val path = when (ref.source) {
            EmojiSource.NEWEMOJI -> "$publicDir/newemoji/${ref.fileName}"
            EmojiSource.ANIM -> "$publicDir/emoji_anim/${ref.fileName}"
            EmojiSource.QQ -> "$publicDir/qqemoji/${ref.fileName}"
        }
        return readDevicePatterns(listOf(RootShell.quote(path)))
    }

    @SuppressLint("SdCardPath")
    private fun emojiPublicDir(accountDir: String): String {
        val marker = "/MicroMsg/"
        val index = accountDir.indexOf(marker)
        if (index >= 0) return accountDir.substring(0, index) + "/files/public/emoji"
        // 这是通过 root shell 读取的微信私有目录（不是本应用的数据目录），不能替换为 Context.filesDir。
        return "/data/data/com.tencent.mm/files/public/emoji"
    }

    // ---------------------------------------------------------------- 底层读取

    private suspend fun cachedBytes(key: String, minBytes: Int, loader: suspend () -> ByteArray?): ByteArray? {
        bytesCache.get(key)?.let { if (it.size >= minBytes) return it }
        val data = loader() ?: return null
        if (data.size < minBytes) return null
        bytesCache.put(key, data)
        return data
    }

    /** 在 root shell 中按候选模式依次查找第一个非空文件，并把内容直接 cat 到内存（只读）。 */
    private suspend fun readDevicePatterns(patterns: List<String>): ByteArray? {
        if (patterns.isEmpty()) return null
        val script = buildString {
            append("for S in")
            patterns.forEach { append(' ').append(it) }
            append("; do if [ -f \"\$S\" ] && [ -s \"\$S\" ]; then cat \"\$S\"; exit 0; fi; done; exit 3\n")
        }
        return shell.execBytes(script, timeoutSeconds = 30)
    }

    /** 读取微信目录中的小型文本配置（只读 cat）。 */
    private suspend fun readDeviceText(paths: List<String>): String? {
        if (paths.isEmpty()) return null
        val script = buildString {
            append("for S in")
            paths.forEach { append(' ').append(RootShell.quote(it)) }
            append("; do if [ -f \"\$S\" ] && [ -s \"\$S\" ]; then cat \"\$S\"; exit 0; fi; done; exit 3\n")
        }
        val result = shell.exec(script, timeoutSeconds = 20)
        return result.stdout.takeIf { result.success && it.isNotBlank() }
    }

    private fun readDemoAsset(relative: String): ByteArray? = runCatching {
        context.assets.open("demo/media/$relative").use { input ->
            input.readBytes().takeIf { it.isNotEmpty() }
        }
    }.getOrNull()

    private fun readAssetBytes(path: String): ByteArray? = runCatching {
        context.assets.open(path).use { input -> input.readBytes().takeIf { it.isNotEmpty() } }
    }.getOrNull()

    private fun readTextAsset(path: String): String? = runCatching {
        context.assets.open(path).use { input -> String(input.readBytes(), Charsets.UTF_8) }
    }.getOrNull()

    /** 解析批量 base64 输出：`@@PREFIX:key` 标记开始一个文件，后续行是 base64 数据。 */
    private fun decodeBase64Blocks(stdout: String, prefix: String, onBlock: (String, ByteArray) -> Unit) {
        var currentKey: String? = null
        val base64 = StringBuilder()
        fun flush() {
            val key = currentKey ?: return
            val encoded = base64.toString()
            base64.setLength(0)
            if (encoded.isEmpty()) return
            val bytes = runCatching { Base64.decode(encoded, Base64.DEFAULT) }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) onBlock(key, bytes)
        }
        for (line in stdout.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.startsWith(prefix)) {
                flush()
                currentKey = trimmed.removePrefix(prefix).trim().takeIf { it.isNotEmpty() }
            } else if (currentKey != null && trimmed.isNotEmpty()) {
                base64.append(trimmed)
            }
        }
        flush()
    }

    private fun cleanupPlaybackDir() {
        runCatching {
            playbackDir.listFiles()?.forEach { file ->
                if (System.currentTimeMillis() - file.lastModified() > PLAYBACK_MAX_AGE_MS) file.delete()
            }
        }
    }

    private fun validHash(raw: String?): String? {
        val value = raw?.trim()?.lowercase(Locale.US).orEmpty()
        return value.takeIf { it.length in 16..64 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } }
    }

    private fun safeFileName(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty() || value.length > 128) return null
        if (".." in value || value.contains('/') || value.contains('\\')) return null
        return value.takeIf { SAFE_NAME.matches(it) }
    }

    private fun md5Hex(value: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    companion object {
        private const val MAX_AVATAR_BATCH = 80
        private const val MAX_STICKER_BATCH = 40
        private const val STICKER_RECHECK_MS = 800L
        private const val EMOJI_RETRY_MS = 30_000L
        private const val SILK_SAMPLE_RATE = 24000
        private const val WAV_HEADER_BYTES = 44L
        private const val PLAYBACK_MAX_AGE_MS = 24 * 60 * 60 * 1000L
        private const val MAX_UPLOAD_BYTES = 1L shl 30
        private const val MAX_STICKER_DOWNLOAD_BYTES = 16 * 1024 * 1024
        private const val BYTES_CACHE_BYTES = 48 * 1024 * 1024
        private const val STICKER_CACHE_BYTES = 32 * 1024 * 1024
        private const val EMOJI_CACHE_BYTES = 12 * 1024 * 1024
        private val SAFE_NAME = Regex("^[A-Za-z0-9_.-]+$")
    }
}
