package com.wetrace.app.ui.export

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Polyline
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.wetrace.app.data.model.ExportFormat

fun formatIcon(format: ExportFormat): ImageVector = when (format) {
    ExportFormat.HTML -> Icons.Rounded.Language
    ExportFormat.SVG -> Icons.Rounded.Polyline
    ExportFormat.EXCEL -> Icons.Rounded.GridOn
    ExportFormat.CSV -> Icons.AutoMirrored.Rounded.Article
    ExportFormat.PNG -> Icons.Rounded.Image
}

fun formatShortLabel(format: ExportFormat): String = when (format) {
    ExportFormat.HTML -> "HTML"
    ExportFormat.SVG -> "SVG"
    ExportFormat.EXCEL -> "Excel"
    ExportFormat.CSV -> "CSV"
    ExportFormat.PNG -> "PNG"
}

@Composable
fun formatContainerColor(format: ExportFormat): Color = when (format) {
    ExportFormat.HTML -> MaterialTheme.colorScheme.primaryContainer
    ExportFormat.SVG -> MaterialTheme.colorScheme.secondaryContainer
    ExportFormat.EXCEL -> MaterialTheme.colorScheme.tertiaryContainer
    ExportFormat.CSV -> MaterialTheme.colorScheme.surfaceContainerHigh
    ExportFormat.PNG -> MaterialTheme.colorScheme.surfaceContainerHighest
}

@Composable
fun formatContentColor(format: ExportFormat): Color = when (format) {
    ExportFormat.HTML -> MaterialTheme.colorScheme.onPrimaryContainer
    ExportFormat.SVG -> MaterialTheme.colorScheme.onSecondaryContainer
    ExportFormat.EXCEL -> MaterialTheme.colorScheme.onTertiaryContainer
    ExportFormat.CSV -> MaterialTheme.colorScheme.onSurface
    ExportFormat.PNG -> MaterialTheme.colorScheme.onSurface
}
