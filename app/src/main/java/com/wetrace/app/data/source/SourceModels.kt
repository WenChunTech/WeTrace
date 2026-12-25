package com.wetrace.app.data.source

import java.io.File

/** 已通过 root 只读复制到应用缓存目录的快照。 */
data class SnapshotInfo(
    val dbFile: File,
    val walFile: File?,
    val shmFile: File?,
    val sourcePath: String,
    val dbSizeBytes: Long,
    val sha256: String,
)

data class ImeiCandidate(
    val value: String,
    val source: String,
)

data class PasswordCandidate(
    val password: String,
    val source: String,
)

/** 自动识别出的候选口令集合。 */
data class CredentialSet(
    val uinCandidates: List<String>,
    val imeiCandidates: List<ImeiCandidate>,
    val passwords: List<PasswordCandidate>,
    val keyInfoText: String?,
) {
    val primaryUin: String? get() = uinCandidates.firstOrNull()
}

/** 数据源（真实设备或调试演示）交付给解密管线的全部输入。 */
data class SourceBundle(
    val snapshot: SnapshotInfo,
    val credentials: CredentialSet,
    val sourceLabel: String,
    val accountDir: String,
    val isDemo: Boolean = false,
)

data class WeChatAccount(
    val dataRoot: String,
    val accountDir: String,
    val dbPath: String,
    val dbSizeBytes: Long,
    val modifiedAtSeconds: Long,
    val walSizeBytes: Long,
) {
    val accountHash: String get() = accountDir.substringAfterLast('/')
    val hasWal: Boolean get() = walSizeBytes > 0
}

data class DecryptResult(
    val password: String,
    val source: String,
    val plainFile: File,
)
