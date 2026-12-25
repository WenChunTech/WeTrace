package com.wetrace.app.data.media

import android.graphics.Bitmap

/**
 * 开源构建中的占位实现：WXGF / HEVC 表情解码模块不在本仓库中。
 *
 * 完整实现位于本地私有源码目录 `app/src/private/`（不纳入版本控制）。
 */
object WxgfDecoder {
    data class Result(
        val frames: List<Bitmap>,
        val frameDurationMs: Int = 100,
    )

    @Suppress("UNUSED_PARAMETER")
    suspend fun decode(wxgf: ByteArray, maxFrames: Int = 120): Result? = null
}
