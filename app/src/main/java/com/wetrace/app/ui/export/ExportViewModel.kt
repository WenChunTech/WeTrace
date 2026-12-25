package com.wetrace.app.ui.export

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wetrace.app.data.export.ExportManager
import com.wetrace.app.data.export.ExportPreview
import com.wetrace.app.data.model.DateRange
import com.wetrace.app.data.model.ExportFormat
import com.wetrace.app.data.model.ExportQuery
import com.wetrace.app.data.model.ExportRecord
import com.wetrace.app.data.model.MessageCategory
import com.wetrace.app.data.prefs.ArchivePreferences
import com.wetrace.app.data.remote.MediaServerConfig
import com.wetrace.app.export.ExportUploadService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ExportUiState(
    val running: Boolean = false,
    val format: ExportFormat? = null,
    val scopeLabel: String = "",
    val done: Int = 0,
    val total: Int = 0,
    /** 导出前准备阶段（例如上传媒体）的说明与进度；total 为 0 表示不在准备阶段。 */
    val stage: String = "",
    val stageDone: Int = 0,
    val stageTotal: Int = 0,
    /** 是否由前台服务在后台执行（可离开应用，完成后发送通知）。 */
    val background: Boolean = false,
    val result: ExportRecord? = null,
    val error: String? = null,
)

sealed interface PreviewUiState {
    data object Idle : PreviewUiState
    data class Loading(val format: ExportFormat, val scopeLabel: String) : PreviewUiState
    data class Ready(val preview: ExportPreview, val query: ExportQuery) : PreviewUiState
    data class Error(val message: String) : PreviewUiState
}

class ExportViewModel(
    private val manager: ExportManager,
    private val preferences: ArchivePreferences,
    private val appContext: Context,
) : ViewModel() {
    /** 导出状态由 ViewModel 协程与后台上传服务共享。 */
    val state: StateFlow<ExportUiState> = ExportProgressBus.state

    private val _preview = MutableStateFlow<PreviewUiState>(PreviewUiState.Idle)
    val preview: StateFlow<PreviewUiState> = _preview.asStateFlow()
    private var previewJob: Job? = null

    val history: StateFlow<List<ExportRecord>> = preferences.exportHistory.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList(),
    )

    val mediaServerConfig: StateFlow<MediaServerConfig> = preferences.mediaServerConfig.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MediaServerConfig.DEFAULT,
    )

    val backgroundUpload: StateFlow<Boolean> = preferences.backgroundUpload.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = false,
    )

    fun setBackgroundUpload(enabled: Boolean) {
        viewModelScope.launch { preferences.saveBackgroundUpload(enabled) }
    }

    /**
     * 开始正式导出。`background = true` 时交给 [ExportUploadService] 以前台服务方式执行：
     * 离开应用或退出界面都不会中断上传，完成后发送系统通知；否则在当前界面协程中执行并显示进度弹窗。
     */
    fun start(query: ExportQuery, format: ExportFormat, background: Boolean = false) {
        if (state.value.running) return
        val initial = ExportUiState(
            running = true,
            format = format,
            scopeLabel = previewLabel(query),
            done = 0,
            total = 0,
            background = background,
        )
        ExportProgressBus.set(initial)
        if (background) {
            ExportUploadService.start(appContext, query, format, initial.scopeLabel)
            return
        }
        viewModelScope.launch {
            try {
                val record = manager.export(
                    query = query,
                    format = format,
                    onProgress = { done, total ->
                        ExportProgressBus.update { current ->
                            if (current.running) current.copy(done = done, total = total) else current
                        }
                    },
                    onStage = { label, done, total ->
                        ExportProgressBus.update { current ->
                            if (!current.running) {
                                current
                            } else if (total <= 0) {
                                current.copy(stage = "", stageDone = 0, stageTotal = 0)
                            } else {
                                current.copy(stage = label, stageDone = done, stageTotal = total)
                            }
                        }
                    },
                )
                ExportProgressBus.set(ExportUiState(result = record))
            } catch (cancelled: CancellationException) {
                ExportProgressBus.set(ExportUiState())
                throw cancelled
            } catch (t: Throwable) {
                ExportProgressBus.set(
                    ExportUiState(
                        error = t.message?.takeIf { it.isNotBlank() } ?: "导出失败，请重试",
                    ),
                )
            }
        }
    }

    fun dismiss() {
        ExportProgressBus.resetIfIdle()
    }

    /** 生成导出预览：只在本地渲染，不上传任何媒体，也不写入“下载/WeTrace”。 */
    fun startPreview(query: ExportQuery, format: ExportFormat) {
        if (state.value.running) return
        previewJob?.cancel()
        _preview.value = PreviewUiState.Loading(format = format, scopeLabel = previewLabel(query))
        previewJob = viewModelScope.launch {
            try {
                val result = manager.preview(query, format)
                _preview.value = PreviewUiState.Ready(preview = result, query = query)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                _preview.value = PreviewUiState.Error(
                    message = t.message?.takeIf { it.isNotBlank() } ?: "预览生成失败，请重试",
                )
            }
        }
    }

    fun dismissPreview() {
        previewJob?.cancel()
        previewJob = null
        _preview.value = PreviewUiState.Idle
    }

    /** 预览页点击“确认导出”：关闭预览并开始正式导出单个文件。 */
    fun confirmPreviewExport(background: Boolean = false) {
        val ready = _preview.value as? PreviewUiState.Ready ?: return
        dismissPreview()
        start(ready.query, ready.preview.format, background = background)
    }

    fun removeHistory(record: ExportRecord) {
        viewModelScope.launch { manager.removeHistory(record.id) }
    }

    private val _historyMessage = MutableStateFlow<String?>(null)
    val historyMessage: StateFlow<String?> = _historyMessage.asStateFlow()

    fun consumeHistoryMessage() {
        _historyMessage.value = null
    }

    /** 批量清除导出记录；`deleteFiles = true` 时同时删除“下载/WeTrace”中的源文件。 */
    fun clearHistory(records: List<ExportRecord>, deleteFiles: Boolean) {
        if (records.isEmpty()) return
        viewModelScope.launch {
            val message = runCatching { manager.removeHistory(records, deleteFiles) }
                .getOrElse { "清除失败：${it.message ?: "请重试"}" }
            _historyMessage.value = message
        }
    }

    private fun previewLabel(query: ExportQuery): String {
        val base = when {
            !query.keyword.isNullOrBlank() -> "搜索“${query.keyword.trim().take(20)}”"
            query.talkers != null -> if (query.talkers.size == 1) "单个会话" else "${query.talkers.size} 个会话"
            else -> "全部会话"
        }
        val extras = buildList {
            if (query.category != MessageCategory.ALL) add(query.category.label)
            if (query.dateRange != DateRange.ALL) add(query.dateRange.label)
        }
        return if (extras.isEmpty()) base else "$base · ${extras.joinToString(" · ")}"
    }
}
