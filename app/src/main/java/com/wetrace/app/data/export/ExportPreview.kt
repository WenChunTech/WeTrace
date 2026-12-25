package com.wetrace.app.data.export

import com.wetrace.app.data.model.ExportFormat

/** 导出预览中的一张工作表（Excel 双表 / CSV 单表）。 */
data class ExportPreviewSheet(
    val title: String,
    val columns: List<String>,
    val rows: List<List<String>>,
)

/**
 * 导出前预览数据：包含完整范围统计，以及用于展示的截断内容。
 * 所有格式都只对应 1 个导出文件，预览不会改变正式导出的范围。
 */
data class ExportPreview(
    val format: ExportFormat,
    val scopeLabel: String,
    val totalMessages: Int,
    val totalConversations: Int,
    val shownMessages: Int,
    val shownConversations: Int,
    val truncated: Boolean,
    val sheets: List<ExportPreviewSheet> = emptyList(),
    /** HTML 预览已生成到应用缓存目录，可直接用 WebView 加载。 */
    val htmlPath: String? = null,
    /** PNG 预览已生成到应用缓存目录，可直接解码显示。 */
    val imagePath: String? = null,
    /** SVG 预览已生成到应用缓存目录，可直接用 WebView 加载（支持切换会话与搜索）。 */
    val svgPath: String? = null,
)
