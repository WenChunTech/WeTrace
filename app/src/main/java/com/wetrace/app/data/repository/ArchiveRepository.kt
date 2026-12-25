package com.wetrace.app.data.repository

import android.content.Context
import android.os.StatFs
import com.wetrace.app.data.db.ChatDatabase
import com.wetrace.app.data.db.DecryptionException
import com.wetrace.app.data.db.DecryptionUnavailableException
import com.wetrace.app.data.db.SqlCipherDecryptor
import com.wetrace.app.data.db.UnsupportedSchemaException
import com.wetrace.app.data.media.MediaRepository
import com.wetrace.app.data.model.ArchiveInfo
import com.wetrace.app.data.model.ImportStage
import com.wetrace.app.data.model.ImportState
import com.wetrace.app.data.prefs.ArchivePreferences
import com.wetrace.app.data.source.CredentialParser
import com.wetrace.app.data.source.DemoDataProvider
import com.wetrace.app.data.source.SourceBundle
import com.wetrace.app.data.source.WeChatAccount
import com.wetrace.app.data.source.WeChatDataSource
import com.wetrace.app.util.Formatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

private class ImportFailure(
    val title: String,
    val hint: String,
    val needsManualPassword: Boolean = false,
    val needsRoot: Boolean = false,
) : Exception(title)

class ArchiveRepository(
    private val context: Context,
    private val preferences: ArchivePreferences,
    private val dataSource: WeChatDataSource,
    private val demoProvider: DemoDataProvider,
    private val decryptor: SqlCipherDecryptor,
    private val mediaRepository: MediaRepository,
) {
    private val archiveDir = File(context.filesDir, "archive")
    private val archiveFile = File(archiveDir, "wechat_plain.db")
    private val stagingFile = File(archiveDir, "wechat_plain.db.staging")
    private val workDir = File(context.cacheDir, "import_work")
    private val importMutex = Mutex()

    private val _archiveInfo = MutableStateFlow<ArchiveInfo?>(null)
    val archiveInfo: StateFlow<ArchiveInfo?> = _archiveInfo.asStateFlow()

    private val _initializing = MutableStateFlow(true)
    val initializing: StateFlow<Boolean> = _initializing.asStateFlow()

    private val _importState = MutableStateFlow<ImportState>(ImportState.Idle)
    val importState: StateFlow<ImportState> = _importState.asStateFlow()

    private val _archiveVersion = MutableStateFlow(0)
    val archiveVersion: StateFlow<Int> = _archiveVersion.asStateFlow()

    @Volatile
    private var database: ChatDatabase? = null

    fun requireDatabase(): ChatDatabase = database ?: throw IllegalStateException("本机归档尚未就绪")

    fun databaseOrNull(): ChatDatabase? = database

    fun resetImportState() {
        if (_importState.value !is ImportState.Running) {
            _importState.value = ImportState.Idle
        }
    }

    suspend fun initialize() {
        if (!_initializing.value) return
        try {
            val saved = preferences.archiveInfo.first()
            if (saved != null && archiveFile.isFile) {
                val db = withContext(Dispatchers.IO) { ChatDatabase(archiveFile) }
                val stats = withContext(Dispatchers.IO) { db.getStats() }
                if (stats.messageCount > 0) {
                    database?.close()
                    database = db
                    val info = saved.copy(
                        messageCount = stats.messageCount,
                        conversationCount = stats.conversationCount,
                        firstMessageAt = stats.firstMessageAt,
                        lastMessageAt = stats.lastMessageAt,
                        archiveBytes = archiveFile.length(),
                    )
                    _archiveInfo.value = info
                    mediaRepository.bind(info)
                    mediaRepository.bindEmojiKey(withContext(Dispatchers.IO) { runCatching { db.emojiKey() }.getOrNull() })
                } else {
                    db.close()
                    deleteArchiveFiles()
                    runCatching { preferences.clearArchive() }
                }
            } else if (saved != null) {
                runCatching { preferences.clearArchive() }
            }
        } catch (t: Throwable) {
            runCatching { database?.close() }
            database = null
            deleteArchiveFiles()
            runCatching { preferences.clearArchive() }
            _archiveInfo.value = null
            mediaRepository.bind(null)
            mediaRepository.bindEmojiKey(null)
        } finally {
            _initializing.value = false
        }
    }

    suspend fun isRootAvailable(): Boolean = withContext(Dispatchers.IO) { dataSource.isRootAvailable() }

    suspend fun discoverAccounts(): List<WeChatAccount> = dataSource.discoverAccounts()

    suspend fun importFromAccount(account: WeChatAccount, manualPassword: String? = null) {
        val root = withContext(Dispatchers.IO) { dataSource.isRootAvailable() }
        if (!root) {
            _importState.value = ImportState.Failed(
                message = "未获取到 root 权限",
                hint = "微迹需要通过 su 以只读方式访问微信数据目录。请在 Root 管理器中授予本应用超级用户权限，然后重试。",
                needsRoot = true,
            )
            return
        }
        runImport(manualPassword) {
            val manual = manualPassword?.trim().orEmpty()
            val credentials = if (manual.isNotEmpty()) {
                CredentialParser.manual(manual)
            } else {
                _importState.value = ImportState.Running(
                    stage = ImportStage.CREDENTIALS,
                    fraction = 0.10f,
                    detail = "正在读取 UIN 与 KeyInfo.bin…",
                )
                val auto = dataSource.readCredentials(account)
                if (auto.passwords.isEmpty()) {
                    throw ImportFailure(
                        title = "未能自动生成候选口令",
                        hint = "没有读取到 UIN 或设备标识。请展开“手动口令”，填写 7 位解密口令后重试。",
                        needsManualPassword = true,
                    )
                }
                auto
            }
            _importState.value = ImportState.Running(
                stage = ImportStage.SNAPSHOT,
                fraction = 0.20f,
                detail = "正在复制 EnMicroMsg.db 与 WAL 只读快照…",
            )
            val snapshot = dataSource.createSnapshot(account, workDir)
            SourceBundle(
                snapshot = snapshot,
                credentials = credentials,
                sourceLabel = "微信数据 · 只读快照",
                accountDir = account.accountDir,
                isDemo = false,
            )
        }
    }

    suspend fun importDemo(manualPassword: String? = null) {
        runImport(manualPassword) {
            _importState.value = ImportState.Running(
                stage = ImportStage.SNAPSHOT,
                fraction = 0.18f,
                detail = "正在载入内置合成样本…",
            )
            val bundle = demoProvider.prepare(workDir)
            val manual = manualPassword?.trim().orEmpty()
            if (manual.isNotEmpty()) bundle.copy(credentials = CredentialParser.manual(manual)) else bundle
        }
    }

    suspend fun clearArchive() {
        importMutex.withLock {
            withContext(Dispatchers.IO) {
                runCatching { database?.close() }
                database = null
                deleteArchiveFiles()
                workDir.deleteRecursively()
            }
            runCatching { preferences.clearArchive() }
            _archiveInfo.value = null
            mediaRepository.bind(null)
            mediaRepository.bindEmojiKey(null)
            _importState.value = ImportState.Idle
            _archiveVersion.update { it + 1 }
        }
    }

    private suspend fun runImport(manualPassword: String?, prepare: suspend () -> SourceBundle) {
        importMutex.withLock {
            try {
                _importState.value = ImportState.Running(
                    stage = ImportStage.LOCATE,
                    fraction = 0.03f,
                    detail = "正在准备导入…",
                )
                withContext(Dispatchers.IO) {
                    archiveDir.mkdirs()
                    workDir.deleteRecursively()
                    stagingFile.delete()
                }
                val bundle = prepare()
                val snapshot = bundle.snapshot
                ensureStorage(snapshot.dbSizeBytes)

                _importState.value = ImportState.Running(
                    stage = ImportStage.DECRYPT,
                    fraction = 0.36f,
                    detail = "正在解密快照并导出明文副本…",
                )
                val result = withContext(Dispatchers.IO) {
                    decryptor.decrypt(snapshot, bundle.credentials.passwords, stagingFile) { candidate ->
                        _importState.value = ImportState.Running(
                            stage = ImportStage.DECRYPT,
                            fraction = 0.40f,
                            detail = "正在校验候选口令（${candidate.source}）…",
                        )
                    }
                }

                _importState.value = ImportState.Running(
                    stage = ImportStage.VERIFY,
                    fraction = 0.78f,
                    detail = "正在执行完整性校验并识别消息表…",
                )
                val stats = withContext(Dispatchers.IO) { ChatDatabase.preparePlainDatabase(stagingFile) }
                if (stats.messageCount <= 0) {
                    throw ImportFailure(
                        title = "数据库中没有可读取的消息",
                        hint = "请确认微信已登录并产生过聊天记录后再试。",
                    )
                }

                _importState.value = ImportState.Running(
                    stage = ImportStage.INDEX,
                    fraction = 0.92f,
                    detail = "正在启用本地搜索索引并切换归档…",
                )
                val newDb = withContext(Dispatchers.IO) { ChatDatabase(stagingFile) }
                try {
                    withContext(Dispatchers.IO) {
                        deleteSidecars(archiveFile)
                        Files.move(
                            stagingFile.toPath(),
                            archiveFile.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE,
                        )
                    }
                } catch (t: Throwable) {
                    newDb.close()
                    throw t
                }
                val oldDb = database
                database = newDb
                runCatching { oldDb?.close() }

                val info = ArchiveInfo(
                    sourcePath = snapshot.sourcePath,
                    sourceLabel = bundle.sourceLabel,
                    importedAt = System.currentTimeMillis(),
                    messageCount = stats.messageCount,
                    conversationCount = stats.conversationCount,
                    firstMessageAt = stats.firstMessageAt,
                    lastMessageAt = stats.lastMessageAt,
                    snapshotBytes = snapshot.dbSizeBytes,
                    archiveBytes = archiveFile.length(),
                    uin = bundle.credentials.primaryUin,
                    keySource = result.source,
                    snapshotSha256 = snapshot.sha256,
                    isDemo = bundle.isDemo,
                    accountDir = bundle.accountDir,
                )
                runCatching { preferences.saveArchive(info) }
                _archiveInfo.value = info
                mediaRepository.bind(info)
                mediaRepository.bindEmojiKey(withContext(Dispatchers.IO) { runCatching { newDb.emojiKey() }.getOrNull() })
                _archiveVersion.update { it + 1 }
                _importState.value = ImportState.Success(info)
            } catch (failure: ImportFailure) {
                stagingFile.delete()
                _importState.value = ImportState.Failed(
                    message = failure.title,
                    hint = failure.hint,
                    needsManualPassword = failure.needsManualPassword,
                    needsRoot = failure.needsRoot,
                )
            } catch (t: Throwable) {
                stagingFile.delete()
                _importState.value = when (t) {
                    is DecryptionUnavailableException -> ImportState.Failed(
                        message = "当前构建未包含数据库解密模块",
                        hint = "开源仓库不包含解密实现。请使用官方发布的安装包，或在本地私有源码目录提供实现后重新构建。",
                    )
                    is DecryptionException -> ImportState.Failed(
                        message = "自动口令未能解开数据库",
                        hint = "已尝试自动提取的全部候选口令。请展开“手动口令”，填写 7 位解密口令后重试。",
                        needsManualPassword = true,
                    )
                    is UnsupportedSchemaException -> ImportState.Failed(
                        message = t.message ?: "无法识别数据库结构",
                        hint = "请确认数据来自微信 Android 版，且主库文件为 EnMicroMsg.db。",
                    )
                    else -> ImportState.Failed(
                        message = t.message?.takeIf { it.isNotBlank() } ?: "导入失败（${t.javaClass.simpleName}）",
                        hint = "请重试；如果微信正在高频写入，可先完全退出微信后再导入。",
                    )
                }
            } finally {
                withContext(Dispatchers.IO) {
                    workDir.deleteRecursively()
                    stagingFile.delete()
                    deleteSidecars(stagingFile)
                }
            }
        }
    }

    private fun ensureStorage(snapshotBytes: Long) {
        val stat = StatFs(context.filesDir.absolutePath)
        val available = stat.availableBytes
        val oldArchive = if (archiveFile.isFile) archiveFile.length() else 0L
        val required = snapshotBytes * 2 + oldArchive + 128L * 1024 * 1024
        if (available < required) {
            throw ImportFailure(
                title = "本机存储空间不足",
                hint = "本次导入约需 ${Formatters.formatBytes(required)} 可用空间（当前可用 ${Formatters.formatBytes(available)}）。" +
                    "请清理空间后重试；快照与明文副本只保存在应用私有目录。",
            )
        }
    }

    private fun deleteArchiveFiles() {
        archiveFile.delete()
        deleteSidecars(archiveFile)
        stagingFile.delete()
        deleteSidecars(stagingFile)
    }

    private fun deleteSidecars(file: File) {
        File(file.parentFile, file.name + "-wal").delete()
        File(file.parentFile, file.name + "-shm").delete()
        File(file.parentFile, file.name + "-journal").delete()
    }
}
