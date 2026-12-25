package com.wetrace.app.data.db

/** 使用候选口令解密数据库失败。 */
class DecryptionException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** 数据库结构不符合微信 Android 主库预期。 */
class UnsupportedSchemaException(message: String) : Exception(message)

/** 当前构建未包含数据库解密实现（解密模块未随开源仓库分发）。 */
class DecryptionUnavailableException : Exception("当前构建未包含数据库解密模块")
