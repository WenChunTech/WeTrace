package com.wetrace.app.demo

import android.content.Context
import com.wetrace.app.data.source.CredentialParser
import com.wetrace.app.data.source.DemoDataProvider
import com.wetrace.app.data.source.SnapshotInfo
import com.wetrace.app.data.source.SourceBundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * 调试版本专用：从 assets/demo 复制内置合成样本。
 * 它复用与真机完全相同的凭据提取、快照解密和索引管线，仅跳过 root 复制步骤。
 */
class DemoProvider(private val context: Context) : DemoDataProvider {
    override val available: Boolean by lazy {
        runCatching { context.assets.open("demo/snapshot.db").close() }.isSuccess
    }

    override suspend fun prepare(workDir: File): SourceBundle = withContext(Dispatchers.IO) {
        check(available) { "演示数据未打包进当前构建" }
        workDir.deleteRecursively()
        workDir.mkdirs()

        val names = listOf(
            "snapshot.db",
            "snapshot.db-wal",
            "snapshot.db-shm",
            "auth_info_key_prefs.xml",
            "system_config_prefs.xml",
            "KeyInfo.bin",
        )
        for (name in names) {
            val target = File(workDir, name)
            val opened = runCatching { context.assets.open("demo/$name") }.getOrNull() ?: continue
            opened.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        }
        val dbFile = File(workDir, "snapshot.db")
        require(dbFile.isFile && dbFile.length() > 0) { "演示数据库缺失" }
        val wal = File(workDir, "snapshot.db-wal").takeIf { it.isFile && it.length() > 0 }
        val shm = File(workDir, "snapshot.db-shm").takeIf { it.isFile && it.length() > 0 }

        val authXml = File(workDir, "auth_info_key_prefs.xml").takeIf { it.isFile }?.readText()
        val sysXml = File(workDir, "system_config_prefs.xml").takeIf { it.isFile }?.readText()
        val keyInfo = File(workDir, "KeyInfo.bin").takeIf { it.isFile }?.readBytes()

        val credentials = CredentialParser.build(
            authXml = authXml,
            systemXml = sysXml,
            keyInfoBytes = keyInfo,
            androidId = "demo-device-android-id",
        )
        SourceBundle(
            snapshot = SnapshotInfo(
                dbFile = dbFile,
                walFile = wal,
                shmFile = shm,
                sourcePath = "assets/demo/snapshot.db",
                dbSizeBytes = dbFile.length(),
                sha256 = sha256(dbFile),
            ),
            credentials = credentials,
            sourceLabel = "演示数据 · 合成样本",
            accountDir = "demo/6132e36678b98689af003b5cdd1db671",
            isDemo = true,
        )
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
