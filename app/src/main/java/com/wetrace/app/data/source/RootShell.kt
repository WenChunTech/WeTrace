package com.wetrace.app.data.source

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
) {
    val success: Boolean get() = exitCode == 0
}

/**
 * 通过 `su -c` 执行只读 shell 命令。
 * 所有调用都只读取微信数据目录，不向原始目录写入任何内容。
 */
class RootShell {
    suspend fun isRootAvailable(): Boolean {
        val result = exec("id", timeoutSeconds = 45)
        return result.success && result.stdout.contains("uid=0")
    }

    suspend fun exec(command: String, timeoutSeconds: Long = 60): ShellResult = withContext(Dispatchers.IO) {
        try {
            val process = ProcessBuilder("su", "-c", command).start()
            val out = StringBuilder()
            val err = StringBuilder()
            val outReader = thread(name = "wetrace-su-out", isDaemon = true) {
                runCatching {
                    process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        val buffer = CharArray(8192)
                        while (true) {
                            val count = reader.read(buffer)
                            if (count < 0) break
                            out.append(buffer, 0, count)
                        }
                    }
                }
            }
            val errReader = thread(name = "wetrace-su-err", isDaemon = true) {
                runCatching {
                    process.errorStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        val buffer = CharArray(2048)
                        while (true) {
                            val count = reader.read(buffer)
                            if (count < 0) break
                            err.append(buffer, 0, count)
                        }
                    }
                }
            }
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                process.waitFor(2, TimeUnit.SECONDS)
            }
            outReader.join(1200)
            errReader.join(1200)
            val exit = if (finished) process.exitValue() else -2
            val stderr = if (!finished) "命令执行超时" else err.toString().trim()
            ShellResult(exit, out.toString(), stderr)
        } catch (t: Throwable) {
            ShellResult(-1, "", t.message ?: "无法执行 su")
        }
    }

    /**
     * 以二进制方式执行只读命令并读取 stdout（用于 `cat` 微信目录中的头像、图片、语音、表情等）。
     * 只有命令正常退出（exitCode == 0）时才返回字节；超时或超过 [maxBytes] 时返回 null。
     */
    suspend fun execBytes(
        command: String,
        timeoutSeconds: Long = 60,
        maxBytes: Int = DEFAULT_MAX_BYTES,
    ): ByteArray? = withContext(Dispatchers.IO) {
        try {
            val process = ProcessBuilder("su", "-c", command).start()
            val out = ByteArrayOutputStream()
            var overflow = false
            val outReader = thread(name = "wetrace-su-bin-out", isDaemon = true) {
                runCatching {
                    process.inputStream.use { input ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (out.size() + count > maxBytes) {
                                overflow = true
                                break
                            }
                            out.write(buffer, 0, count)
                        }
                    }
                }
            }
            val errReader = thread(name = "wetrace-su-bin-err", isDaemon = true) {
                runCatching { process.errorStream.use { it.readBytes() } }
            }
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished || overflow) {
                process.destroyForcibly()
                process.waitFor(2, TimeUnit.SECONDS)
            }
            outReader.join(1500)
            errReader.join(500)
            val exit = if (finished && !overflow) process.exitValue() else -2
            if (exit == 0 && !overflow && out.size() > 0) out.toByteArray() else null
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * 以流式方式执行只读命令，把 stdout 直接写入本地文件（用于视频原文件、聊天文件附件等大文件，
     * 不占用应用堆内存）。命令正常退出且输出非空时返回 true；超时、超限或失败时删除目标文件并返回 false。
     */
    suspend fun streamToFile(
        command: String,
        output: File,
        timeoutSeconds: Long = 900,
        maxBytes: Long = DEFAULT_MAX_STREAM_BYTES,
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            output.parentFile?.mkdirs()
            val process = ProcessBuilder("su", "-c", command).start()
            val overflow = AtomicBoolean(false)
            val written = AtomicLong(0L)
            val outReader = thread(name = "wetrace-su-stream-out", isDaemon = true) {
                runCatching {
                    process.inputStream.use { input ->
                        FileOutputStream(output).use { out ->
                            val buffer = ByteArray(256 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                val total = written.addAndGet(count.toLong())
                                if (total > maxBytes) {
                                    overflow.set(true)
                                    runCatching { process.destroyForcibly() }
                                    break
                                }
                                out.write(buffer, 0, count)
                            }
                            out.flush()
                        }
                    }
                }
            }
            val errReader = thread(name = "wetrace-su-stream-err", isDaemon = true) {
                runCatching { process.errorStream.use { it.readBytes() } }
            }
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                process.waitFor(2, TimeUnit.SECONDS)
            }
            outReader.join(3000)
            errReader.join(500)
            val exit = if (finished && !overflow.get()) runCatching { process.exitValue() }.getOrDefault(-2) else -2
            if (exit == 0 && !overflow.get() && output.isFile && output.length() > 0) {
                true
            } else {
                output.delete()
                false
            }
        } catch (_: Throwable) {
            output.delete()
            false
        }
    }

    companion object {
        private const val DEFAULT_MAX_BYTES = 64 * 1024 * 1024
        private const val DEFAULT_MAX_STREAM_BYTES = 1L shl 30

        fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
    }
}
