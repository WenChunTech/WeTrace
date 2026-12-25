package com.wetrace.app.data.source

import android.annotation.SuppressLint
import android.content.Context
import java.io.File

/** 调试版可提供内置合成样本，用于在没有微信数据库的设备上验证完整管线。 */
interface DemoDataProvider {
    val available: Boolean
    suspend fun prepare(workDir: File): SourceBundle
}

fun interface AndroidIdProvider {
    fun androidId(): String?
}

class ContextAndroidIdProvider(private val context: Context) : AndroidIdProvider {
    @SuppressLint("HardwareIds")
    override fun androidId(): String? = runCatching {
        android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.ANDROID_ID)
    }.getOrNull()
}
