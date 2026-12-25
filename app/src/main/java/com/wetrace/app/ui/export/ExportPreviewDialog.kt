package com.wetrace.app.ui.export

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.wetrace.app.data.export.ExportPreview
import com.wetrace.app.data.model.ExportFormat
import com.wetrace.app.ui.components.WeFilterChip
import com.wetrace.app.util.Formatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 导出预览弹层：加载/错误/预览内容三态，由 ExportViewModel.preview 驱动。 */
@Composable
fun ExportPreviewOverlay(
    state: PreviewUiState,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    when (state) {
        PreviewUiState.Idle -> Unit
        is PreviewUiState.Loading -> PreviewLoadingDialog(state, onDismiss)
        is PreviewUiState.Error -> PreviewErrorDialog(state.message, onDismiss)
        is PreviewUiState.Ready -> PreviewContentDialog(
            preview = state.preview,
            onDismiss = onDismiss,
            onConfirm = onConfirm,
        )
    }
}

@Composable
private fun PreviewLoadingDialog(state: PreviewUiState.Loading, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 360.dp),
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 16.dp,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(62.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Visibility,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(30.dp),
                    )
                }
                Spacer(Modifier.height(16.dp))
                Text("正在生成预览", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "${state.format.label} · ${state.scopeLabel}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(18.dp))
                CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 2.5.dp)
            }
        }
    }
}

@Composable
private fun PreviewErrorDialog(message: String, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 360.dp),
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 16.dp,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(62.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.errorContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(32.dp),
                    )
                }
                Spacer(Modifier.height(16.dp))
                Text("无法生成预览", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = message.ifBlank { "生成预览时出现异常，请重试。" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text("知道了", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun PreviewContentDialog(
    preview: ExportPreview,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭预览")
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("导出预览", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = "${preview.format.label} · ${preview.scopeLabel}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            text = when (preview.format) {
                                ExportFormat.PNG -> "长图预览"
                                ExportFormat.SVG -> "矢量预览"
                                else -> "1 个文件"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                }
                PreviewSummaryBanner(
                    preview = preview,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                Spacer(Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    when (preview.format) {
                        ExportFormat.HTML -> WebPreview(preview.htmlPath.orEmpty())
                        ExportFormat.SVG -> WebPreview(preview.svgPath.orEmpty())
                        ExportFormat.EXCEL, ExportFormat.CSV -> TablePreview(preview)
                        ExportFormat.PNG -> ImagePreview(preview.imagePath.orEmpty())
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 3.dp,
                    shadowElevation = 10.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Text("继续调整")
                        }
                        Button(
                            onClick = onConfirm,
                            modifier = Modifier
                                .weight(1.4f)
                                .height(50.dp),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FileDownload,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("确认导出", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewSummaryBanner(preview: ExportPreview, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = when (preview.format) {
                        ExportFormat.PNG ->
                            "将生成 PNG 长图（内容过长时自动分页）· 包含所选全部 ${preview.totalConversations} 个会话"
                        ExportFormat.SVG ->
                            "将生成 1 个 SVG 矢量图（可在浏览器中切换会话与搜索）· 包含所选全部 ${preview.totalConversations} 个会话"
                        else ->
                            "将生成 1 个 ${preview.format.extension.uppercase()} 文件 · 包含所选全部 ${preview.totalConversations} 个会话"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.height(3.dp))
            Text(
                text = "共 ${Formatters.formatCount(preview.totalMessages)} 条消息 · ${preview.scopeLabel}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (preview.truncated) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = when (preview.format) {
                        ExportFormat.HTML, ExportFormat.SVG ->
                            "预览展示前 ${preview.shownConversations} 个会话的 ${Formatters.formatCount(preview.shownMessages)} 条消息，导出文件包含全部内容。"
                        ExportFormat.PNG ->
                            "预览展示第 1 页（前 ${preview.shownConversations} 个会话的 ${Formatters.formatCount(preview.shownMessages)} 条消息），导出文件包含全部内容。"
                        else ->
                            "预览展示前 ${Formatters.formatCount(preview.shownMessages)} 条消息，导出文件包含全部内容。"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebPreview(htmlPath: String) {
    val url = remember(htmlPath) { "file://$htmlPath" }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = true
                settings.allowContentAccess = true
                settings.setSupportZoom(true)
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                webViewClient = WebViewClient()
                setBackgroundColor(AndroidColor.TRANSPARENT)
                tag = null
            }
        },
        update = { webView ->
            if (webView.tag != url) {
                webView.tag = url
                webView.loadUrl(url)
            }
        },
        onRelease = { it.destroy() },
    )
}

@Composable
private fun ImagePreview(imagePath: String) {
    var failed by remember(imagePath) { mutableStateOf(false) }
    val bitmap by produceState<android.graphics.Bitmap?>(initialValue = null, imagePath) {
        value = if (imagePath.isBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                runCatching { BitmapFactory.decodeFile(imagePath) }.getOrNull()
            }
        }
        if (value == null) failed = true
    }
    val current = bitmap
    if (current == null) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            if (failed) {
                Text(
                    text = "无法加载预览图片",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 2.5.dp)
            }
        }
        return
    }
    val imageBitmap = remember(current) { current.asImageBitmap() }
    val vScroll = rememberScrollState()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp)
            .verticalScroll(vScroll),
        contentAlignment = Alignment.TopCenter,
    ) {
        Image(
            bitmap = imageBitmap,
            contentDescription = "导出预览长图",
            contentScale = ContentScale.FillWidth,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp)),
        )
    }
}

@Composable
private fun TablePreview(preview: ExportPreview) {
    var selectedSheet by remember(preview) { mutableIntStateOf(0) }
    val sheet = preview.sheets.getOrNull(selectedSheet) ?: return
    Column(modifier = Modifier.fillMaxSize()) {
        if (preview.sheets.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                preview.sheets.forEachIndexed { index, item ->
                    WeFilterChip(
                        label = item.title,
                        selected = index == selectedSheet,
                        onClick = { selectedSheet = index },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        if (sheet.rows.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "没有可预览的消息",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Column
        }
        val hScroll = rememberScrollState()
        val vScroll = rememberScrollState()
        val widths = remember(sheet.columns.size) { previewColumnWidths(sheet.columns.size) }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surface)
                .horizontalScroll(hScroll),
        ) {
            Column(modifier = Modifier.verticalScroll(vScroll)) {
                Row(modifier = Modifier.background(MaterialTheme.colorScheme.primaryContainer)) {
                    sheet.columns.forEachIndexed { index, column ->
                        PreviewCell(text = column, width = widths.getOrElse(index) { widths.last() }, header = true)
                    }
                }
                sheet.rows.forEachIndexed { rowIndex, row ->
                    Row(
                        modifier = Modifier.background(
                            if (rowIndex % 2 == 0) {
                                MaterialTheme.colorScheme.surface
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                        ),
                    ) {
                        row.forEachIndexed { index, cell ->
                            PreviewCell(
                                text = cell,
                                width = widths.getOrElse(index) { widths.last() },
                                header = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewCell(text: String, width: Dp, header: Boolean) {
    Text(
        text = text,
        modifier = Modifier
            .width(width)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        style = if (header) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodySmall,
        fontWeight = if (header) FontWeight.SemiBold else FontWeight.Normal,
        color = if (header) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        maxLines = if (header) 1 else 3,
        overflow = TextOverflow.Ellipsis,
    )
}

private fun previewColumnWidths(count: Int): List<Dp> = when (count) {
    6 -> listOf(110.dp, 138.dp, 84.dp, 48.dp, 68.dp, 260.dp)
    5 -> listOf(130.dp, 56.dp, 68.dp, 138.dp, 240.dp)
    else -> List(count) { 120.dp }
}
