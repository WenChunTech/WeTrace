package com.wetrace.app.demo

import android.content.Context
import com.wetrace.app.data.source.DemoDataProvider
import com.wetrace.app.data.source.SourceBundle
import java.io.File

/** 正式版本不包含演示样本。 */
class DemoProvider(@Suppress("UNUSED_PARAMETER") context: Context) : DemoDataProvider {
    override val available: Boolean = false

    override suspend fun prepare(workDir: File): SourceBundle {
        throw IllegalStateException("正式版本不包含演示数据")
    }
}
