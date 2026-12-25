package com.wetrace.app.data.media

/**
 * 开源构建中的占位实现：微信加密表情解密模块不在本仓库中。
 *
 * 完整实现位于本地私有源码目录 `app/src/private/`（不纳入版本控制）。
 * 占位实现仍保留常见明文图片格式的识别，方便直接展示未加密的图片资源。
 */
object EmojiCrypto {
    fun isPlainImage(data: ByteArray): Boolean {
        if (data.size < 12) return false
        if (data[0] == 'G'.code.toByte() && data[1] == 'I'.code.toByte() && data[2] == 'F'.code.toByte()) return true
        if (data[0] == 0x89.toByte() && data[1] == 'P'.code.toByte() && data[2] == 'N'.code.toByte() && data[3] == 'G'.code.toByte()) return true
        if (data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte() && data[2] == 0xFF.toByte()) return true
        if (data[0] == 'R'.code.toByte() && data[1] == 'I'.code.toByte() && data[2] == 'F'.code.toByte() && data[3] == 'F'.code.toByte() &&
            data[8] == 'W'.code.toByte() && data[9] == 'E'.code.toByte() && data[10] == 'B'.code.toByte() && data[11] == 'P'.code.toByte()
        ) {
            return true
        }
        return false
    }

    fun isWxgf(data: ByteArray): Boolean =
        data.size >= 16 &&
            data[0] == 'w'.code.toByte() && data[1] == 'x'.code.toByte() &&
            data[2] == 'g'.code.toByte() && data[3] == 'f'.code.toByte()

    /** 未包含解密模块时无法解开加密表情。 */
    @Suppress("UNUSED_PARAMETER")
    fun decrypt(data: ByteArray, emojiKey: String?): ByteArray? = null
}
