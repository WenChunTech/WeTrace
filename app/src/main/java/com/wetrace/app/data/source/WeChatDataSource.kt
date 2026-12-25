package com.wetrace.app.data.source

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * 在已 root 的 Android 设备上发现微信数据目录，并以只读方式复制数据库快照。
 * 所有对 `/data/.../com.tencent.mm` 的操作只有 `stat` / `cat` / `od` / `cp`，不包含任何写命令。
 */
class WeChatDataSource(
    private val shell: RootShell,
    private val androidIdProvider: AndroidIdProvider,
) {
    suspend fun isRootAvailable(): Boolean = shell.isRootAvailable()

    suspend fun discoverAccounts(): List<WeChatAccount> {
        val script = """
            emit() {
              base="${'$'}1"
              db="${'$'}2"
              [ -f "${'$'}db" ] || return 0
              size=${'$'}(stat -c %s "${'$'}db" 2>/dev/null) || return 0
              mtime=${'$'}(stat -c %Y "${'$'}db" 2>/dev/null) || return 0
              wal=0
              if [ -f "${'$'}db-wal" ]; then
                wal=${'$'}(stat -c %s "${'$'}db-wal" 2>/dev/null)
                [ -n "${'$'}wal" ] || wal=0
              fi
              echo "ACC|${'$'}base|${'$'}db|${'$'}size|${'$'}mtime|${'$'}wal"
            }
            FOUND=0
            for base in \
              /data_mirror/data_ce/null/0/com.tencent.mm \
              /data_mirror/data_ce/default/0/com.tencent.mm \
              /data/user/0/com.tencent.mm \
              /data/data/com.tencent.mm; do
              if [ -d "${'$'}base/MicroMsg" ]; then
                for db in "${'$'}base"/MicroMsg/*/EnMicroMsg.db; do
                  [ -f "${'$'}db" ] || continue
                  emit "${'$'}base" "${'$'}db"
                  FOUND=1
                done
                if [ "${'$'}FOUND" = "1" ]; then break; fi
              fi
            done
            if [ "${'$'}FOUND" = "0" ]; then
              find /data_mirror/data_ce -maxdepth 7 -type f -name EnMicroMsg.db 2>/dev/null | head -10 | while IFS= read -r db; do
                base=${'$'}{db%/MicroMsg/*}
                emit "${'$'}base" "${'$'}db"
              done
            fi
        """.trimIndent()
        val result = shell.exec(script, timeoutSeconds = 45)
        if (!result.success && result.stdout.isBlank()) {
            throw IOException(result.stderr.ifBlank { "无法枚举微信数据目录" })
        }
        val accounts = result.stdout.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("ACC|") }
            .mapNotNull { line ->
                val parts = line.split("|", limit = 6)
                if (parts.size < 6) return@mapNotNull null
                val base = parts[1]
                val dbPath = parts[2]
                val size = parts[3].toLongOrNull() ?: return@mapNotNull null
                val mtime = parts[4].toLongOrNull() ?: 0L
                val wal = parts[5].toLongOrNull() ?: 0L
                WeChatAccount(
                    dataRoot = base,
                    accountDir = dbPath.substringBeforeLast('/'),
                    dbPath = dbPath,
                    dbSizeBytes = size,
                    modifiedAtSeconds = mtime,
                    walSizeBytes = wal,
                )
            }
            .distinctBy { it.dbPath }
            .sortedByDescending { it.modifiedAtSeconds }
            .toList()
        return accounts
    }

    /** 只读复制 EnMicroMsg.db 及其 WAL/SHM 到应用缓存目录，并计算快照摘要。 */
    suspend fun createSnapshot(account: WeChatAccount, workDir: File): SnapshotInfo = withContext(Dispatchers.IO) {
        workDir.deleteRecursively()
        if (!workDir.mkdirs() && !workDir.isDirectory) {
            throw IOException("无法创建临时工作目录")
        }
        val uid = android.os.Process.myUid()
        val dst = workDir.absolutePath
        val src = account.dbPath
        val script = """
            SRC=${RootShell.quote(src)}
            DST=${RootShell.quote(dst)}
            if [ -f "${'$'}SRC-wal" ]; then cp "${'$'}SRC-wal" "${'$'}DST/snapshot.db-wal" || exit 11; fi
            cp "${'$'}SRC" "${'$'}DST/snapshot.db" || exit 12
            if [ -f "${'$'}SRC-wal" ]; then cp "${'$'}SRC-wal" "${'$'}DST/snapshot.db-wal" || exit 13; fi
            if [ -f "${'$'}SRC-shm" ]; then cp "${'$'}SRC-shm" "${'$'}DST/snapshot.db-shm" || exit 14; fi
            if chown $uid:$uid "${'$'}DST"/snapshot.db* 2>/dev/null; then
              :
            else
              chmod 666 "${'$'}DST"/snapshot.db* 2>/dev/null || true
            fi
            stat -c %s "${'$'}DST/snapshot.db"
        """.trimIndent()
        val result = shell.exec(script, timeoutSeconds = 180)
        val dbFile = File(workDir, "snapshot.db")
        if (!result.success || !dbFile.isFile || dbFile.length() == 0L) {
            throw IOException("复制只读快照失败：${result.stderr.ifBlank { "退出码 ${result.exitCode}" }}")
        }
        val walFile = File(workDir, "snapshot.db-wal").takeIf { it.isFile && it.length() > 0 }
        val shmFile = File(workDir, "snapshot.db-shm").takeIf { it.isFile && it.length() > 0 }
        SnapshotInfo(
            dbFile = dbFile,
            walFile = walFile,
            shmFile = shmFile,
            sourcePath = src,
            dbSizeBytes = dbFile.length(),
            sha256 = sha256(dbFile),
        )
    }

    /** 读取 UIN / KeyInfo.bin 等口令材料；这些文件同样只通过 `cat` / `od` 读取。 */
    suspend fun readCredentials(account: WeChatAccount): CredentialSet = withContext(Dispatchers.IO) {
        val base = RootShell.quote(account.dataRoot)
        val script = """
            echo 'WT_AUTH_BEGIN'
            cat $base/shared_prefs/auth_info_key_prefs.xml 2>/dev/null || true
            echo ''
            echo 'WT_AUTH_END'
            echo 'WT_SYS_BEGIN'
            cat $base/shared_prefs/system_config_prefs.xml 2>/dev/null || true
            echo ''
            echo 'WT_SYS_END'
            echo 'WT_KEY_BEGIN'
            od -A n -t x1 -v $base/files/KeyInfo.bin 2>/dev/null | tr -d ' \n' || true
            echo ''
            echo 'WT_KEY_END'
        """.trimIndent()
        val result = shell.exec(script, timeoutSeconds = 30)
        if (!result.success && result.stdout.isBlank()) {
            throw IOException(result.stderr.ifBlank { "读取口令材料失败" })
        }
        val authXml = section(result.stdout, "WT_AUTH_BEGIN", "WT_AUTH_END")
        val sysXml = section(result.stdout, "WT_SYS_BEGIN", "WT_SYS_END")
        val keyHex = section(result.stdout, "WT_KEY_BEGIN", "WT_KEY_END").filter { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
        val keyBytes = hexToBytes(keyHex)
        CredentialParser.build(
            authXml = authXml,
            systemXml = sysXml,
            keyInfoBytes = keyBytes,
            androidId = androidIdProvider.androidId(),
        )
    }

    private fun section(text: String, begin: String, end: String): String {
        val start = text.indexOf(begin)
        if (start < 0) return ""
        val contentStart = start + begin.length
        val stop = text.indexOf(end, contentStart)
        if (stop < 0) return ""
        return text.substring(contentStart, stop).trim()
    }

    private fun hexToBytes(hex: String): ByteArray? {
        if (hex.isEmpty() || hex.length % 2 != 0) return null
        return runCatching {
            ByteArray(hex.length / 2) { index ->
                hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
            }
        }.getOrNull()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }
}
