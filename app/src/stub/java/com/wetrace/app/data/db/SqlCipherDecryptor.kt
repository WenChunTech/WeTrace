package com.wetrace.app.data.db

import com.wetrace.app.data.source.DecryptResult
import com.wetrace.app.data.source.PasswordCandidate
import com.wetrace.app.data.source.SnapshotInfo
import java.io.File

/**
 * 开源构建中的占位实现：数据库解密模块不在本仓库中。
 *
 * 完整实现位于本地私有源码目录 `app/src/private/`（不纳入版本控制），
 * 存在时 Gradle 会自动用它替代本占位实现。
 */
class SqlCipherDecryptor {
    @Suppress("UNUSED_PARAMETER")
    fun decrypt(
        snapshot: SnapshotInfo,
        passwords: List<PasswordCandidate>,
        outFile: File,
        onAttempt: (PasswordCandidate) -> Unit = {},
    ): DecryptResult = throw DecryptionUnavailableException()
}
