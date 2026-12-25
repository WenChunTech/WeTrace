package com.wetrace.app.data.source

/**
 * 开源构建中的占位实现：口令派生与 KeyInfo 解析模块不在本仓库中。
 *
 * 完整实现位于本地私有源码目录 `app/src/private/`（不纳入版本控制）。
 */
object CredentialParser {
    /** 未包含口令派生模块时，自动提取不会产生候选口令。 */
    @Suppress("UNUSED_PARAMETER")
    fun build(
        authXml: String?,
        systemXml: String?,
        keyInfoBytes: ByteArray?,
        androidId: String?,
    ): CredentialSet = CredentialSet(
        uinCandidates = emptyList(),
        imeiCandidates = emptyList(),
        passwords = emptyList(),
        keyInfoText = null,
    )

    fun manual(password: String): CredentialSet = CredentialSet(
        uinCandidates = emptyList(),
        imeiCandidates = emptyList(),
        passwords = listOf(PasswordCandidate(password.trim(), "手动输入的口令")),
        keyInfoText = null,
    )
}
