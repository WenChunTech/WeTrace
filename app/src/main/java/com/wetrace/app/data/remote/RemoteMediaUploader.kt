package com.wetrace.app.data.remote

import com.wetrace.app.data.model.ExportFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * 把二进制非文本媒体上传到用户配置的媒体服务器，并返回可用于 HTML / SVG 的远程地址。
 *
 * - 只上传二进制资源（头像、内置表情 PNG、图片缩略图、视频封面、表情包、语音/视频原文件），聊天文本不会离开本机；
 * - 同一份内容按 SHA-256 去重：本次导出内按语义 key 命中内存缓存，跨导出按 `sha256 -> url` 命中本地 TSV 缓存，避免重复上传；
 * - 连续失败 3 次后熔断本次导出，调用方立即回退为内嵌 data URI，不会逐张等待超时；
 * - 任何失败都返回 null，由调用方决定回退策略。
 */
class RemoteMediaUploader(
    config: MediaServerConfig,
    private val cacheFile: File? = null,
) {
    data class Stats(
        val uploaded: Int = 0,
        val reused: Int = 0,
        val failed: Int = 0,
        val bytesUploaded: Long = 0L,
        val circuitOpen: Boolean = false,
    ) {
        val succeeded: Int get() = uploaded + reused
        val attempted: Int get() = uploaded + reused + failed
    }

    private val baseUrl: String = config.normalizedBaseUrl
    private val token: String = config.token.trim()
    private val lock = Any()
    private val memory = HashMap<String, String?>()
    private val persistent = HashMap<String, String>()
    private var stats = Stats()
    private var consecutiveFailures = 0

    /** 大文件流式上传时的字节级进度回调（name、已上传字节、总字节），在 IO 线程调用。 */
    @Volatile
    var transferListener: ((name: String, uploaded: Long, total: Long) -> Unit)? = null

    init {
        loadCache()
    }

    val isUsable: Boolean get() = baseUrl.isNotEmpty()

    /** 上传一份二进制资源；`key` 为本次导出内的语义去重键（例如 `image:<hash>`）。返回远程 URL，失败返回 null。 */
    suspend fun upload(
        key: String,
        bytes: ByteArray,
        kind: String,
        name: String,
        mimeHint: String? = null,
    ): String? {
        if (baseUrl.isEmpty() || bytes.isEmpty()) return null
        synchronized(lock) {
            if (memory.containsKey(key)) return memory[key]
        }
        val sha = sha256Hex(bytes)
        synchronized(lock) {
            if (memory.containsKey(key)) return memory[key]
            if (stats.circuitOpen) {
                memory[key] = null
                stats = stats.copy(failed = stats.failed + 1)
                return null
            }
            persistent[sha]?.let { url ->
                memory[key] = url
                stats = stats.copy(reused = stats.reused + 1)
                return url
            }
        }
        return withContext(Dispatchers.IO) {
            val url = runCatching { postBytes(bytes, kind, name, mimeHint) }.getOrNull()
            synchronized(lock) {
                if (url != null) {
                    memory[key] = url
                    persistent[sha] = url
                    appendCache(sha, url)
                    stats = stats.copy(
                        uploaded = stats.uploaded + 1,
                        bytesUploaded = stats.bytesUploaded + bytes.size,
                    )
                    consecutiveFailures = 0
                    url
                } else {
                    memory[key] = null
                    stats = stats.copy(failed = stats.failed + 1)
                    consecutiveFailures++
                    if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                        stats = stats.copy(circuitOpen = true)
                    }
                    null
                }
            }
        }
    }

    /**
     * 流式上传本地文件（视频原文件、语音 WAV、文件附件等，单文件最大 1 GB）。
     * 读取文件计算 SHA-256 后复用去重缓存，上传过程按 256 KB 分块写入 HTTP 流，不会把整个文件读入内存。
     */
    suspend fun uploadFile(
        key: String,
        file: File,
        kind: String,
        name: String,
        mimeHint: String? = null,
    ): String? {
        if (baseUrl.isEmpty() || !file.isFile) return null
        val length = file.length()
        if (length <= 0L || length > MAX_UPLOAD_BYTES) return null
        synchronized(lock) {
            if (memory.containsKey(key)) return memory[key]
        }
        val sha = withContext(Dispatchers.IO) { runCatching { sha256Hex(file) }.getOrNull() } ?: return null
        synchronized(lock) {
            if (memory.containsKey(key)) return memory[key]
            if (stats.circuitOpen) {
                memory[key] = null
                stats = stats.copy(failed = stats.failed + 1)
                return null
            }
            persistent[sha]?.let { url ->
                memory[key] = url
                stats = stats.copy(reused = stats.reused + 1)
                return url
            }
        }
        return withContext(Dispatchers.IO) {
            val url = runCatching { postFile(file, length, kind, name, mimeHint) }.getOrNull()
            synchronized(lock) {
                if (url != null) {
                    memory[key] = url
                    persistent[sha] = url
                    appendCache(sha, url)
                    stats = stats.copy(
                        uploaded = stats.uploaded + 1,
                        bytesUploaded = stats.bytesUploaded + length,
                    )
                    consecutiveFailures = 0
                    url
                } else {
                    memory[key] = null
                    stats = stats.copy(failed = stats.failed + 1)
                    consecutiveFailures++
                    if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                        stats = stats.copy(circuitOpen = true)
                    }
                    null
                }
            }
        }
    }

    /** 查询本次导出内某个语义 key 是否已经尝试过上传（成功或失败），避免导出阶段重复读取大文件。 */
    fun isAttempted(key: String): Boolean = synchronized(lock) { memory.containsKey(key) }

    /** 取本次导出内已缓存的远程地址；未尝试或失败时返回 null。 */
    fun cachedUrl(key: String): String? = synchronized(lock) { memory[key] }

    fun snapshot(): Stats = synchronized(lock) { stats }

    fun hasSucceeded(): Boolean = synchronized(lock) { stats.succeeded > 0 }

    /** 导出前快速探测服务器是否可用；不可达时调用方直接回退为内嵌媒体，避免逐个资源超时。 */
    suspend fun ping(): Boolean = withContext(Dispatchers.IO) {
        if (baseUrl.isEmpty()) return@withContext false
        runCatching {
            fetchHealth(baseUrl, token, timeoutMs = 2_500).optString("status") == "ok"
        }.getOrDefault(false)
    }

    /** 生成导出完成弹窗中的媒体上传摘要；没有尝试上传时返回空字符串。 */
    fun summary(format: ExportFormat?): String {
        val current = snapshot()
        if (current.attempted == 0) return ""
        val isExcel = format == ExportFormat.EXCEL
        val noun = if (isExcel) "语音/视频" else "媒体"
        val parts = ArrayList<String>()
        if (current.uploaded > 0) {
            parts += "已上传 ${current.uploaded} 个${noun}到服务器"
        }
        if (current.reused > 0) {
            if (parts.isEmpty()) parts += "复用服务器已有 ${current.reused} 个$noun" else parts += "复用 ${current.reused} 个"
        }
        if (current.failed > 0) {
            parts += if (isExcel) "${current.failed} 个上传失败，未添加链接" else "${current.failed} 个上传失败，已改为内嵌"
        }
        if (current.circuitOpen) {
            parts += if (isExcel) "服务器连接中断，其余未上传" else "服务器连接中断，其余媒体已改为内嵌"
        }
        return parts.joinToString("，")
    }

    private fun postBytes(bytes: ByteArray, kind: String, name: String, mimeHint: String?): String {
        val conn = (URL("$baseUrl/api/upload").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            instanceFollowRedirects = false
            setFixedLengthStreamingMode(bytes.size)
            setRequestProperty("Content-Type", mimeHint?.takeIf { it.isNotBlank() } ?: "application/octet-stream")
            setRequestProperty("Accept", "application/json")
            if (token.isNotEmpty()) setRequestProperty("X-WeTrace-Token", token)
            if (kind.isNotBlank()) setRequestProperty("X-WeTrace-Kind", kind)
            if (name.isNotBlank()) setRequestProperty("X-WeTrace-Name", URLEncoder.encode(name, "UTF-8"))
        }
        try {
            conn.outputStream.use { it.write(bytes) }
            return readUploadResponse(conn)
        } finally {
            conn.disconnect()
        }
    }

    private fun postFile(file: File, length: Long, kind: String, name: String, mimeHint: String?): String {
        val conn = (URL("$baseUrl/api/upload").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            // 大文件（最大 1 GB）在移动网络下可能持续较长时间，读超时放宽到 30 分钟。
            readTimeout = STREAM_READ_TIMEOUT_MS
            doOutput = true
            instanceFollowRedirects = false
            setFixedLengthStreamingMode(length)
            setRequestProperty("Content-Type", mimeHint?.takeIf { it.isNotBlank() } ?: "application/octet-stream")
            setRequestProperty("Accept", "application/json")
            if (token.isNotEmpty()) setRequestProperty("X-WeTrace-Token", token)
            if (kind.isNotBlank()) setRequestProperty("X-WeTrace-Kind", kind)
            if (name.isNotBlank()) setRequestProperty("X-WeTrace-Name", URLEncoder.encode(name, "UTF-8"))
        }
        try {
            conn.outputStream.use { raw ->
                FileInputStream(file).use { input ->
                    val buffer = ByteArray(256 * 1024)
                    var uploaded = 0L
                    var lastNotify = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        raw.write(buffer, 0, count)
                        uploaded += count
                        val now = System.currentTimeMillis()
                        if (now - lastNotify >= 300 || uploaded >= length) {
                            lastNotify = now
                            runCatching { transferListener?.invoke(name, uploaded, length) }
                        }
                    }
                    raw.flush()
                }
            }
            return readUploadResponse(conn)
        } finally {
            conn.disconnect()
        }
    }

    private fun readUploadResponse(conn: HttpURLConnection): String {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        if (code !in 200..299) throw IOException("HTTP $code")
        val url = JSONObject(text).optString("url").trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) throw IOException("响应缺少 url")
        return url
    }

    private fun loadCache() {
        val file = cacheFile ?: return
        if (!file.isFile) return
        runCatching {
            file.forEachLine { line ->
                val parts = line.split('\t')
                if (parts.size >= 3 && parts[0] == baseUrl) {
                    val sha = parts[1].trim()
                    val url = parts[2].trim()
                    if (sha.length == 64 && url.startsWith("http")) persistent[sha] = url
                }
            }
        }
    }

    private fun appendCache(sha: String, url: String) {
        val file = cacheFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            FileOutputStream(file, true).use { output ->
                output.write("$baseUrl\t$sha\t$url\n".toByteArray(Charsets.UTF_8))
            }
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 4_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val STREAM_READ_TIMEOUT_MS = 30 * 60 * 1000
        private const val MAX_CONSECUTIVE_FAILURES = 3

        /** 单个文件上传上限：1 GB（与服务端 WETRACE_MAX_MB=1024 保持一致）。 */
        const val MAX_UPLOAD_BYTES = 1L shl 30

        fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

        private fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        }

        fun md5Hex(value: String): String = MessageDigest.getInstance("MD5")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

        /** 检查服务器地址是否可达且为微迹媒体服务器。 */
        suspend fun testConnection(config: MediaServerConfig): Result<String> = withContext(Dispatchers.IO) {
            val base = config.normalizedBaseUrl
            if (base.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("请先填写服务器地址"))
            }
            if (!MediaServerConfig.isValidBaseUrl(base)) {
                return@withContext Result.failure(IllegalArgumentException("服务器地址格式不正确，例如 http://192.168.1.10:8080"))
            }
            runCatching {
                val json = fetchHealth(base, config.token.trim(), timeoutMs = 5_000)
                val files = json.optInt("files", 0)
                val version = json.optString("version").takeIf { it.isNotBlank() }?.let { " v$it" }.orEmpty()
                "连接成功$version · 服务器已有 $files 个媒体文件"
            }
        }

        private fun fetchHealth(base: String, token: String, timeoutMs: Int): JSONObject {
            val conn = (URL("$base/api/health").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                if (token.isNotEmpty()) setRequestProperty("X-WeTrace-Token", token)
                setRequestProperty("Accept", "application/json")
            }
            try {
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (code !in 200..299) throw IOException("服务器返回 HTTP $code")
                val json = JSONObject(text)
                if (json.optString("status") != "ok") throw IOException("该地址不是微迹媒体服务器")
                return json
            } finally {
                conn.disconnect()
            }
        }
    }
}
