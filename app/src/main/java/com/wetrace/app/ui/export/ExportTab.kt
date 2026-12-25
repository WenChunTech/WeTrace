package com.wetrace.app.ui.export

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.EditCalendar
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wetrace.app.data.model.ArchiveInfo
import com.wetrace.app.data.model.DateRange
import com.wetrace.app.data.model.ExportFormat
import com.wetrace.app.data.model.ExportQuery
import com.wetrace.app.data.model.ExportRecord
import com.wetrace.app.data.model.MessageCategory
import com.wetrace.app.ui.components.DateRangeSaver
import com.wetrace.app.ui.components.WeDateRangePickerDialog
import com.wetrace.app.ui.components.WeFilterChip
import com.wetrace.app.ui.home.ConversationsUiState
import com.wetrace.app.util.Formatters

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExportTab(
    info: ArchiveInfo,
    conversationsState: ConversationsUiState,
    exportViewModel: ExportViewModel,
    onOpenSettings: () -> Unit = {},
) {
    val exportState by exportViewModel.state.collectAsStateWithLifecycle()
    val previewState by exportViewModel.preview.collectAsStateWithLifecycle()
    val history by exportViewModel.history.collectAsStateWithLifecycle()
    val mediaServerConfig by exportViewModel.mediaServerConfig.collectAsStateWithLifecycle()
    val backgroundUpload by exportViewModel.backgroundUpload.collectAsStateWithLifecycle()
    val remoteMediaEnabled = mediaServerConfig.isActive
    val context = LocalContext.current
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { /* 未授予时后台导出仍会执行，只是完成通知可能不会显示 */ }

    var scopeAll by rememberSaveable { mutableStateOf(true) }
    var selectedTalkers by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var dateRange by rememberSaveable(stateSaver = DateRangeSaver) { mutableStateOf(DateRange.ALL) }
    var selectedFormat by rememberSaveable { mutableStateOf(ExportFormat.HTML) }
    var showPicker by rememberSaveable { mutableStateOf(false) }
    var showDatePicker by rememberSaveable { mutableStateOf(false) }
    var historySelecting by rememberSaveable { mutableStateOf(false) }
    var selectedHistoryIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var pendingHistoryAction by remember { mutableStateOf<HistoryClearAction?>(null) }

    val historyMessage by exportViewModel.historyMessage.collectAsStateWithLifecycle()
    LaunchedEffect(historyMessage) {
        val message = historyMessage ?: return@LaunchedEffect
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        exportViewModel.consumeHistoryMessage()
    }
    LaunchedEffect(history) {
        val ids = history.map { it.id }.toSet()
        selectedHistoryIds = selectedHistoryIds.filter { it in ids }
        if (history.isEmpty()) historySelecting = false
    }

    val conversations = conversationsState.allConversations
    val targetConversations = if (scopeAll) conversations else conversations.filter { it.talker in selectedTalkers }
    val estimatedCount: Int? = if (!conversationsState.loading && dateRange.isAll) {
        targetConversations.sumOf { it.messageCount }
    } else {
        null
    }
    val customEmpty = !scopeAll && selectedTalkers.isEmpty()
    val canExport = !exportState.running && !customEmpty && (estimatedCount == null || estimatedCount > 0)
    val supportsRemoteUpload = selectedFormat == ExportFormat.HTML ||
        selectedFormat == ExportFormat.SVG ||
        selectedFormat == ExportFormat.EXCEL
    val startInBackground = backgroundUpload && remoteMediaEnabled && supportsRemoteUpload
    val currentQuery = ExportQuery(
        talkers = if (scopeAll) null else selectedTalkers,
        category = MessageCategory.ALL,
        dateRange = dateRange,
        fileStem = "聊天记录",
    )
    val buttonText = when {
        exportState.running -> "正在导出…"
        customEmpty -> "请先选择会话"
        estimatedCount != null -> "导出 ${Formatters.formatCount(estimatedCount)} 条"
        else -> "导出所选范围"
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 26.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(top = 14.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "导出",
                        style = MaterialTheme.typography.headlineLarge.copy(fontSize = 28.sp),
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "把归档带到任何地方",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (remoteMediaEnabled) {
                        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.8f)
                    } else {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (remoteMediaEnabled) Icons.Rounded.CloudUpload else Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = if (remoteMediaEnabled) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            },
                            modifier = Modifier.size(13.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = if (remoteMediaEnabled) "远程媒体" else "本地生成",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (remoteMediaEnabled) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            },
                        )
                    }
                }
            }
        }

        item(key = "scope") {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    SectionHeader(Icons.Rounded.Tune, "导出范围")
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ScopeOption(
                            modifier = Modifier.weight(1f),
                            selected = scopeAll,
                            icon = Icons.Rounded.Groups,
                            title = "全部会话",
                            subtitle = "${Formatters.formatCount(info.conversationCount)} 个会话",
                            onClick = { scopeAll = true },
                        )
                        ScopeOption(
                            modifier = Modifier.weight(1f),
                            selected = !scopeAll,
                            icon = Icons.Rounded.Checklist,
                            title = "自选会话",
                            subtitle = if (selectedTalkers.isEmpty()) "尚未选择" else "已选 ${selectedTalkers.size} 个",
                            onClick = { scopeAll = false },
                        )
                    }
                    if (!scopeAll) {
                        Spacer(Modifier.height(12.dp))
                        FilledTonalButton(
                            onClick = { showPicker = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Icon(Icons.Rounded.Checklist, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (selectedTalkers.isEmpty()) "选择会话" else "调整已选会话（${selectedTalkers.size}）",
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }
        }

        item(key = "date") {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    SectionHeader(Icons.Rounded.CalendarMonth, "时间范围")
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DateRange.PRESETS.forEach { range ->
                            WeFilterChip(
                                label = range.label,
                                selected = dateRange == range,
                                onClick = { dateRange = range },
                            )
                        }
                        WeFilterChip(
                            label = if (dateRange.isCustom) dateRange.label else "自定义时间",
                            selected = dateRange.isCustom,
                            leadingIcon = Icons.Rounded.EditCalendar,
                            onClick = { showDatePicker = true },
                        )
                    }
                    if (dateRange.isCustom) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "包含 ${dateRange.label} 全天（按本地时间计算），可再次点击“自定义时间”修改。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item(key = "format") {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    SectionHeader(Icons.Rounded.FileDownload, "导出格式")
                    Spacer(Modifier.height(12.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ExportFormat.entries.chunked(2).forEach { rowFormats ->
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                rowFormats.forEach { format ->
                                    FormatTile(
                                        format = format,
                                        selected = selectedFormat == format,
                                        onClick = { selectedFormat = format },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = selectedFormat.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 19.sp,
                    )
                }
            }
        }

        item(key = "server") {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    SectionHeader(Icons.Rounded.CloudUpload, "媒体服务器与上传")
                    Spacer(Modifier.height(10.dp))
                    if (remoteMediaEnabled) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "已开启 · ${mediaServerConfig.displayHost}",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "只在正式导出时上传头像、图片、语音、视频、文件等二进制非文本资源；预览不会上传，聊天文本不会上传。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    lineHeight = 18.sp,
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            TextButton(onClick = onOpenSettings) {
                                Text("配置")
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = "后台上传", style = MaterialTheme.typography.titleSmall)
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = if (supportsRemoteUpload) {
                                        "上传文件多或较大（单文件最大 1 GB）时在后台继续执行，可离开应用；完成后发送通知。"
                                    } else {
                                        "当前格式不上传媒体；选择 HTML / SVG / Excel 时可开启后台上传。"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    lineHeight = 18.sp,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Switch(
                                checked = backgroundUpload,
                                enabled = supportsRemoteUpload,
                                onCheckedChange = { checked ->
                                    exportViewModel.setBackgroundUpload(checked)
                                    if (checked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.POST_NOTIFICATIONS,
                                        ) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        runCatching {
                                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        }
                                    }
                                },
                            )
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = "未配置上传服务器", style = MaterialTheme.typography.titleSmall)
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "配置服务器后，正式导出的 HTML / SVG 中语音、视频可直接播放，文件可打开或预览；预览不会上传任何媒体。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    lineHeight = 18.sp,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            FilledTonalButton(onClick = onOpenSettings) {
                                Text("配置")
                            }
                        }
                    }
                }
            }
        }

        item(key = "action") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(top = 2.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = { exportViewModel.startPreview(currentQuery, selectedFormat) },
                        enabled = canExport && previewState !is PreviewUiState.Loading,
                        modifier = Modifier
                            .weight(1f)
                            .height(56.dp),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("预览", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = {
                            exportViewModel.start(
                                currentQuery,
                                selectedFormat,
                                background = startInBackground,
                            )
                        },
                        enabled = canExport,
                        modifier = Modifier
                            .weight(1.7f)
                            .height(56.dp),
                        shape = RoundedCornerShape(20.dp),
                    ) {
                        if (exportState.running) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(19.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(20.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = buttonText,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "导出内容不设数据量上限（超长文本完整保留；PNG 自动分页为多张、页数不限；Excel 超长自动续行、超出单表行数自动续分工作表），包含所选全部会话；SVG / HTML 可在浏览器中切换会话与搜索；预览不会写入下载目录，也不会上传任何媒体。" +
                        if (remoteMediaEnabled) {
                            if (startInBackground) {
                                "已开启媒体服务器与后台上传：正式导出时在后台执行并上传非文本媒体，完成后发送通知。"
                            } else {
                                "已开启媒体服务器：正式导出 HTML / SVG 时上传非文本媒体，页面中可直接播放语音/视频并打开文件；Excel 会内嵌缩略图并附语音/视频链接。"
                            }
                        } else {
                            ""
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 18.sp,
                )
            }
        }

        item(key = "history-header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("最近导出", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = if (history.isEmpty()) {
                            "文件保存在 下载/WeTrace"
                        } else {
                            "${history.size} 条记录 · 保存在 下载/WeTrace"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (history.isNotEmpty()) {
                    if (historySelecting) {
                        TextButton(
                            onClick = {
                                val all = history.map { it.id }
                                selectedHistoryIds = if (selectedHistoryIds.size == all.size) emptyList() else all
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(if (selectedHistoryIds.size == history.size) "取消全选" else "全选")
                        }
                        TextButton(
                            onClick = {
                                historySelecting = false
                                selectedHistoryIds = emptyList()
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text("完成")
                        }
                    } else {
                        TextButton(
                            onClick = { ExportActions.openFolder(context) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("文件夹")
                        }
                        TextButton(
                            onClick = {
                                historySelecting = true
                                selectedHistoryIds = emptyList()
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("清除")
                        }
                    }
                }
            }
        }

        if (history.isNotEmpty() && historySelecting) {
            item(key = "history-actions") {
                val selectedRecords = history.filter { it.id in selectedHistoryIds }
                val selectedFiles = selectedRecords.sumOf { it.fileCount }
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (selectedRecords.isEmpty()) {
                                    "请选择要清除的导出记录"
                                } else {
                                    "已选 ${selectedRecords.size} 条 · 共 ${selectedFiles} 个文件"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = { pendingHistoryAction = HistoryClearAction.CLEAR_ONLY },
                                enabled = selectedRecords.isNotEmpty(),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("清除记录", maxLines = 1)
                            }
                            Button(
                                onClick = { pendingHistoryAction = HistoryClearAction.DELETE_FILES },
                                enabled = selectedRecords.isNotEmpty(),
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError,
                                ),
                            ) {
                                Text("删除记录和文件", maxLines = 1)
                            }
                        }
                    }
                }
            }
        }

        if (history.isEmpty()) {
            item(key = "history-empty") {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.History,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(21.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text("还没有导出记录", style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "选择范围和格式后点击上方按钮，生成的 HTML、SVG、PNG、Excel、CSV 会显示在这里。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                lineHeight = 18.sp,
                            )
                        }
                    }
                }
            }
        } else {
            items(history, key = { "history-${it.id}" }) { record ->
                val checked = record.id in selectedHistoryIds
                ExportHistoryCard(
                    record = record,
                    selectable = historySelecting,
                    selected = checked,
                    onToggleSelect = {
                        selectedHistoryIds = if (checked) {
                            selectedHistoryIds - record.id
                        } else {
                            selectedHistoryIds + record.id
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    onOpen = { ExportActions.open(context, record) },
                    onShare = { ExportActions.share(context, record) },
                    onOpenFolder = { ExportActions.openFolder(context, record) },
                )
            }
        }

        item(key = "footer") {
            Text(
                text = "导出文件只保存在本机“下载/WeTrace”目录 · 不会上传云端",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
            )
        }
    }

    if (showPicker) {
        ConversationPickerSheet(
            conversations = conversations,
            initialSelected = selectedTalkers,
            onDismiss = { showPicker = false },
            onConfirm = { selected ->
                selectedTalkers = selected
                showPicker = false
            },
        )
    }

    if (showDatePicker) {
        WeDateRangePickerDialog(
            initialRange = dateRange,
            onDismiss = { showDatePicker = false },
            onConfirm = { range ->
                showDatePicker = false
                dateRange = range
            },
        )
    }

    ExportPreviewOverlay(
        state = previewState,
        onDismiss = exportViewModel::dismissPreview,
        onConfirm = { exportViewModel.confirmPreviewExport(background = startInBackground) },
    )

    pendingHistoryAction?.let { action ->
        val targets = history.filter { it.id in selectedHistoryIds }
        val fileTotal = targets.sumOf { it.fileCount }
        AlertDialog(
            onDismissRequest = { pendingHistoryAction = null },
            title = {
                Text(
                    if (action == HistoryClearAction.CLEAR_ONLY) {
                        "清除 ${targets.size} 条导出记录？"
                    } else {
                        "删除 ${targets.size} 条记录及源文件？"
                    },
                )
            },
            text = {
                Text(
                    if (action == HistoryClearAction.CLEAR_ONLY) {
                        "只清除应用内的导出记录，已导出的文件仍保留在 下载/WeTrace。"
                    } else {
                        "将同时删除 下载/WeTrace 中对应的 $fileTotal 个导出文件，删除后无法恢复。"
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        exportViewModel.clearHistory(targets, deleteFiles = action == HistoryClearAction.DELETE_FILES)
                        pendingHistoryAction = null
                        historySelecting = false
                        selectedHistoryIds = emptyList()
                    },
                ) {
                    Text(
                        text = if (action == HistoryClearAction.CLEAR_ONLY) "清除" else "删除",
                        color = if (action == HistoryClearAction.DELETE_FILES) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingHistoryAction = null }) { Text("取消") }
            },
        )
    }
}

private enum class HistoryClearAction { CLEAR_ONLY, DELETE_FILES }

@Composable
private fun SectionHeader(icon: ImageVector, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(19.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(text = title, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun ScopeOption(
    selected: Boolean,
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.height(8.dp))
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun FormatTile(
    format: ExportFormat,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(88.dp),
        shape = RoundedCornerShape(16.dp),
        color = if (selected) {
            formatContainerColor(format).copy(alpha = 0.75f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = formatIcon(format),
                contentDescription = null,
                tint = if (selected) formatContentColor(format) else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = formatShortLabel(format),
                style = MaterialTheme.typography.titleSmall,
                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ExportHistoryCard(
    record: ExportRecord,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onOpenFolder: () -> Unit,
    modifier: Modifier = Modifier,
    selectable: Boolean = false,
    selected: Boolean = false,
    onToggleSelect: () -> Unit = {},
) {
    Surface(
        modifier = modifier.then(
            if (selectable) Modifier.clickable(onClick = onToggleSelect) else Modifier,
        ),
        shape = RoundedCornerShape(20.dp),
        color = if (selectable && selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(
            width = if (selectable && selected) 1.5.dp else 1.dp,
            color = if (selectable && selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selectable) {
                    Checkbox(
                        checked = selected,
                        onCheckedChange = { onToggleSelect() },
                    )
                    Spacer(Modifier.width(2.dp))
                }
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(formatContainerColor(record.format)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = formatIcon(record.format),
                        contentDescription = null,
                        tint = formatContentColor(record.format),
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = record.fileName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${Formatters.formatCount(record.messageCount)} 条" +
                            (if (record.fileCount > 1) " · ${record.fileCount} 个文件" else "") +
                            " · ${Formatters.formatBytes(record.sizeBytes)} · " +
                            Formatters.formatDateTime(record.createdAt),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = record.scopeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!selectable) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val compactPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    TextButton(onClick = onOpen, contentPadding = compactPadding) {
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("打开")
                    }
                    TextButton(onClick = onShare, contentPadding = compactPadding) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("分享")
                    }
                    TextButton(onClick = onOpenFolder, contentPadding = compactPadding) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("文件夹")
                    }
                    Spacer(Modifier.weight(1f))
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Text(
                            text = formatShortLabel(record.format),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
            }
        }
    }
}
