package com.wetrace.app.ui.archive

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wetrace.app.data.model.ArchiveInfo
import com.wetrace.app.data.model.ImportState
import com.wetrace.app.data.remote.MediaServerConfig
import com.wetrace.app.util.Formatters

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    info: ArchiveInfo,
    archiveViewModel: ArchiveViewModel,
    onDismiss: () -> Unit,
    onReimport: () -> Unit,
    onClear: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var confirmClear by remember { mutableStateOf(false) }
    val savedConfig by archiveViewModel.mediaServerConfig.collectAsStateWithLifecycle()
    val testState by archiveViewModel.mediaServerTest.collectAsStateWithLifecycle()
    var baseUrl by remember(savedConfig) { mutableStateOf(savedConfig.baseUrl) }
    var token by remember(savedConfig) { mutableStateOf(savedConfig.token) }
    var enabled by remember(savedConfig) { mutableStateOf(savedConfig.enabled) }
    val draft = MediaServerConfig(baseUrl = baseUrl, token = token, enabled = enabled)
    val urlValid = baseUrl.isBlank() || MediaServerConfig.isValidBaseUrl(baseUrl)
    val canSave = urlValid && !(enabled && baseUrl.isBlank())
    val testing = testState is MediaServerTestState.Testing
    val mediaServerSubtitle = when {
        draft.isActive && draft.normalized() == savedConfig.normalized() -> "已开启 · ${savedConfig.displayHost}"
        draft.isActive -> "已开启 · ${draft.displayHost}（未保存）"
        enabled -> "未开启 · 请填写合法的服务器地址"
        else -> "未开启 · 媒体内嵌在导出文件中"
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
                .imePadding(),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "归档与隐私",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭")
                }
            }
            Spacer(Modifier.height(10.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Storage,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(23.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (info.isDemo) "合成演示样本" else "微信 Android · EnMicroMsg.db",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = if (info.isDemo) "非真实聊天数据，仅用于体验流程" else info.sourceLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 12.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                    )
                    InfoRow("消息总数", "${Formatters.formatCount(info.messageCount)} 条")
                    InfoRow("会话数量", "${info.conversationCount} 个")
                    InfoRow("时间跨度", Formatters.formatRange(info.firstMessageAt, info.lastMessageAt))
                    InfoRow("归档大小", Formatters.formatBytes(info.archiveBytes))
                    InfoRow("原始快照", Formatters.formatBytes(info.snapshotBytes))
                    InfoRow("导入时间", Formatters.formatImportTime(info.importedAt))
                    InfoRow("口令来源", info.keySource)
                    info.uin?.let { InfoRow("UIN", it) }
                    InfoRow("快照摘要", info.snapshotSha256.take(20) + "…")
                    InfoRow("数据来源", info.sourcePath, maxLines = 2)
                }
            }

            Spacer(Modifier.height(14.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.secondaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CloudUpload,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(23.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("媒体服务器（可选）", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = mediaServerSubtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = enabled,
                            onCheckedChange = {
                                enabled = it
                                archiveViewModel.resetMediaServerTest()
                            },
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "开启后，仅正式导出 HTML / SVG / Excel 时把头像、图片、表情、语音、视频、文件附件等二进制非文本资源上传到该服务器（预览不会上传，聊天文本不会上传；单文件最大 1 GB）。导出的 HTML / SVG 中语音、视频可直接播放，文件可打开或预览；服务器不可达或上传失败时自动回退为内嵌或仅显示封面。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 18.sp,
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = {
                            baseUrl = it
                            archiveViewModel.resetMediaServerTest()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("服务器地址") },
                        placeholder = { Text("http://192.168.1.10:8080") },
                        singleLine = true,
                        isError = !urlValid,
                        supportingText = if (!urlValid) {
                            { Text("地址格式不正确，例如 http://192.168.1.10:8080") }
                        } else {
                            null
                        },
                        shape = RoundedCornerShape(14.dp),
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = token,
                        onValueChange = {
                            token = it
                            archiveViewModel.resetMediaServerTest()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("上传令牌（可选）") },
                        placeholder = { Text("与服务器 WETRACE_TOKEN 保持一致") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = { archiveViewModel.testMediaServer(draft.normalized()) },
                            enabled = MediaServerConfig.isValidBaseUrl(baseUrl) && !testing,
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            if (testing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.CloudDone,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Text("测试连接", style = MaterialTheme.typography.labelLarge)
                        }
                        Button(
                            onClick = {
                                archiveViewModel.saveMediaServerConfig(draft)
                                archiveViewModel.resetMediaServerTest()
                            },
                            enabled = canSave,
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text("保存设置", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    when (val state = testState) {
                        is MediaServerTestState.Success -> {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = state.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        is MediaServerTestState.Failure -> {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = state.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        else -> Unit
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
            ) {
                Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                    Icon(
                        imageVector = Icons.Rounded.VerifiedUser,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(21.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text("只读 · 默认离线 · 可清除", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = "微迹默认不联网，也不会写入微信原始数据库。仅当你配置并开启媒体服务器后，导出时才会把二进制非文本媒体上传到该服务器。临时加密快照在导入完成后立即删除，明文归档只保存在应用私有目录，可随时清空。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            lineHeight = 19.sp,
                        )
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            FilledTonalButton(
                onClick = onReimport,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(18.dp),
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(19.dp))
                Spacer(Modifier.width(8.dp))
                Text("重新读取微信数据", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = { confirmClear = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(19.dp))
                Spacer(Modifier.width(8.dp))
                Text("清空本机归档", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = "微迹 WeTrace 1.0.0 · 解密、搜索与导出均在本机完成；仅开启媒体服务器时上传非文本媒体",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空本机归档？") },
            text = {
                Text("将删除应用私有目录中的明文聊天数据库。已导出到“下载/WeTrace”的文件以及微信原始数据库不会受到影响。")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    onDismiss()
                    onClear()
                }) {
                    Text("清空", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String, maxLines: Int = 1) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(76.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 18.sp,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportSheet(
    viewModel: ArchiveViewModel,
    onDismiss: () -> Unit,
) {
    val importState by viewModel.importState.collectAsStateWithLifecycle()
    val discovery by viewModel.discovery.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LaunchedEffect(Unit) { viewModel.discoverAccounts(force = false) }
    LaunchedEffect(importState) {
        if (importState is ImportState.Success) {
            viewModel.resetImportState()
            onDismiss()
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (importState !is ImportState.Running) onDismiss() },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
                .imePadding(),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("重新读取微信数据", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        text = "重新创建只读快照并解密，旧归档在成功后替换",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    enabled = importState !is ImportState.Running,
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭")
                }
            }
            Spacer(Modifier.height(16.dp))
            ImportPanel(
                importState = importState,
                discovery = discovery,
                demoAvailable = viewModel.demoAvailable,
                onDiscover = { force -> viewModel.discoverAccounts(force) },
                onSelectAccount = viewModel::selectAccount,
                onImportSelected = viewModel::importSelected,
                onImportDemo = viewModel::importDemo,
                onRetryPassword = viewModel::retryWithPassword,
            )
        }
    }
}
