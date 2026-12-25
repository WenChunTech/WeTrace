package com.wetrace.app.export

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.wetrace.app.MainActivity
import com.wetrace.app.R
import com.wetrace.app.WeTraceApplication
import com.wetrace.app.data.model.DateRange
import com.wetrace.app.data.model.ExportFormat
import com.wetrace.app.data.model.ExportQuery
import com.wetrace.app.data.model.ExportRecord
import com.wetrace.app.data.model.MessageCategory
import com.wetrace.app.ui.export.ExportProgressBus
import com.wetrace.app.ui.export.ExportUiState
import com.wetrace.app.util.Formatters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * 后台上传服务：以前台服务（dataSync）方式执行正式导出与媒体上传。
 * - 启动后立即显示进度通知，随上传/写入进度更新；
 * - 用户离开应用或关闭界面不会中断；
 * - 完成后发送通知（标题区分“导出完成”与“导出与上传完成”，并附带上传摘要），点击通知回到应用；
 * - 失败时发送失败通知，并在共享状态中记录错误。
 */
class ExportUploadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile
    private var lastNotifyAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val query = parseQuery(intent?.getStringExtra(EXTRA_QUERY))
        val format = runCatching { ExportFormat.valueOf(intent?.getStringExtra(EXTRA_FORMAT).orEmpty()) }.getOrNull()
        if (query == null || format == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val scopeLabel = intent?.getStringExtra(EXTRA_LABEL).orEmpty()
        val initial = ExportUiState(
            running = true,
            format = format,
            scopeLabel = scopeLabel,
            background = true,
        )
        ExportProgressBus.set(initial)
        val notification = buildProgressNotification(initial)
        startForeground(NOTIFICATION_ID_PROGRESS, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        lastNotifyAt = System.currentTimeMillis()

        job?.cancel()
        job = scope.launch {
            try {
                val container = (application as WeTraceApplication).container
                val record = container.exportManager.export(
                    query = query,
                    format = format,
                    onProgress = { done, total ->
                        ExportProgressBus.update { current ->
                            if (current.running) current.copy(done = done, total = total) else current
                        }
                        notifyProgress()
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
                        notifyProgress()
                    },
                )
                ExportProgressBus.set(ExportUiState(result = record))
                showDoneNotification(record)
            } catch (cancelled: CancellationException) {
                ExportProgressBus.set(ExportUiState())
                throw cancelled
            } catch (t: Throwable) {
                val message = t.message?.takeIf { it.isNotBlank() } ?: "导出失败，请重试"
                ExportProgressBus.set(ExportUiState(error = message))
                showErrorNotification(message)
            } finally {
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (job?.isActive == true) {
            ExportProgressBus.set(ExportUiState(error = "后台上传被系统中断，请重新导出"))
        }
        scope.cancel()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- 通知

    private fun ensureChannels() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val progress = NotificationChannel(
            CHANNEL_PROGRESS,
            "导出与上传进度",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "后台导出与上传媒体时的进度通知"
            setShowBadge(false)
        }
        val done = NotificationChannel(
            CHANNEL_DONE,
            "导出与上传结果",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "后台导出完成、上传成功或失败时的通知"
        }
        manager.createNotificationChannel(progress)
        manager.createNotificationChannel(done)
    }

    private fun notifyProgress(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotifyAt < 400) return
        lastNotifyAt = now
        val state = ExportProgressBus.state.value
        if (!state.running) return
        runCatching {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            manager.notify(NOTIFICATION_ID_PROGRESS, buildProgressNotification(state))
        }
    }

    private fun buildProgressNotification(state: ExportUiState): Notification {
        val uploading = state.stageTotal > 0
        val fraction = when {
            uploading -> (state.stageDone.toFloat() / state.stageTotal).coerceIn(0f, 1f)
            state.total > 0 -> (state.done.toFloat() / state.total).coerceIn(0f, 1f)
            else -> 0f
        }
        val percent = (fraction * 100).toInt().coerceIn(0, 100)
        val title = if (uploading) {
            state.stage.ifBlank { "正在上传媒体" }
        } else {
            "正在导出 ${state.format?.label.orEmpty()}".trim()
        }
        val text = when {
            uploading -> "已上传 ${state.stageDone} / ${state.stageTotal} 个资源 · $percent%"
            state.total > 0 -> "已处理 ${Formatters.formatCount(state.done)} / ${Formatters.formatCount(state.total)} 条 · $percent%"
            else -> state.scopeLabel.ifBlank { "正在准备数据…" }
        }
        val indeterminate = !uploading && state.total <= 0
        return NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_wetrace)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(100, percent, indeterminate)
            .build()
    }

    private fun showDoneNotification(record: ExportRecord) {
        val uploadedSummary = record.remoteSummary.takeIf { it.isNotBlank() }
        val title = if (uploadedSummary != null) "导出与上传完成" else "导出完成"
        val text = if (uploadedSummary != null) {
            "媒体已上传到服务器，导出文件已保存到 下载/WeTrace"
        } else {
            "导出文件已保存到 下载/WeTrace"
        }
        val detail = buildString {
            append(record.fileName)
            append(" · ").append(Formatters.formatCount(record.messageCount)).append(" 条消息")
            if (uploadedSummary != null) {
                append("\n").append(uploadedSummary)
            }
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_stat_wetrace)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .build()
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID_DONE, notification)
        }
    }

    private fun showErrorNotification(message: String) {
        val notification = NotificationCompat.Builder(this, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_stat_wetrace)
            .setContentTitle("导出未完成")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID_DONE, notification)
        }
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        private const val EXTRA_QUERY = "query_json"
        private const val EXTRA_FORMAT = "format"
        private const val EXTRA_LABEL = "scope_label"
        private const val CHANNEL_PROGRESS = "wetrace_export_progress"
        private const val CHANNEL_DONE = "wetrace_export_done"
        private const val NOTIFICATION_ID_PROGRESS = 4201
        private const val NOTIFICATION_ID_DONE = 4202

        /** 启动后台上传前台服务；必须在应用处于前台时调用（Android 12+ 前台服务启动限制）。 */
        fun start(context: Context, query: ExportQuery, format: ExportFormat, scopeLabel: String) {
            val intent = Intent(context, ExportUploadService::class.java).apply {
                putExtra(EXTRA_QUERY, queryToJson(query).toString())
                putExtra(EXTRA_FORMAT, format.name)
                putExtra(EXTRA_LABEL, scopeLabel)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        private fun queryToJson(query: ExportQuery): JSONObject = JSONObject().apply {
            put("talkers", query.talkers?.let { JSONArray(it) } ?: JSONObject.NULL)
            put("keyword", query.keyword ?: JSONObject.NULL)
            put("category", query.category.name)
            put("dateRangeKey", query.dateRange.key)
            put("dateRangeStart", query.dateRange.startDate?.toString() ?: JSONObject.NULL)
            put("dateRangeEnd", query.dateRange.endDate?.toString() ?: JSONObject.NULL)
            put("fileStem", query.fileStem)
        }

        private fun parseQuery(raw: String?): ExportQuery? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val json = JSONObject(raw)
                val talkers = json.optJSONArray("talkers")?.let { array ->
                    buildList { for (i in 0 until array.length()) add(array.optString(i)) }
                }
                val category = runCatching { MessageCategory.valueOf(json.optString("category")) }
                    .getOrDefault(MessageCategory.ALL)
                val dateRange = DateRange.fromKey(
                    json.optString("dateRangeKey").takeIf { it.isNotEmpty() && !json.isNull("dateRangeKey") },
                    json.optString("dateRangeStart").takeIf { it.isNotEmpty() && !json.isNull("dateRangeStart") },
                    json.optString("dateRangeEnd").takeIf { it.isNotEmpty() && !json.isNull("dateRangeEnd") },
                )
                ExportQuery(
                    talkers = talkers,
                    keyword = json.optString("keyword").takeIf { it.isNotEmpty() && !json.isNull("keyword") },
                    category = category,
                    dateRange = dateRange,
                    fileStem = json.optString("fileStem").takeIf { it.isNotEmpty() } ?: "聊天记录",
                )
            }.getOrNull()
        }
    }
}
