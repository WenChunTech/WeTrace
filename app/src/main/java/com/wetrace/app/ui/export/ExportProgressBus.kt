package com.wetrace.app.ui.export

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 前台导出（ViewModel 协程）与后台导出服务（ExportUploadService）共享的导出状态。
 * 两者同一时间只会有其一在运行；界面与通知都从这里读取进度与结果。
 */
object ExportProgressBus {
    private val _state = MutableStateFlow(ExportUiState())
    val state: StateFlow<ExportUiState> = _state.asStateFlow()

    fun set(value: ExportUiState) {
        _state.value = value
    }

    fun update(transform: (ExportUiState) -> ExportUiState) {
        _state.update(transform)
    }

    fun resetIfIdle() {
        if (!_state.value.running) _state.value = ExportUiState()
    }
}
