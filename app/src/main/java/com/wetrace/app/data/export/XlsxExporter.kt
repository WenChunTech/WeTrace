package com.wetrace.app.data.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.wetrace.app.data.db.ChatDatabase
import com.wetrace.app.data.media.MediaRepository
import com.wetrace.app.data.model.ChatMessage
import com.wetrace.app.data.model.ExportConversation
import com.wetrace.app.data.model.MessageFilter
import com.wetrace.app.data.model.MessageKind
import com.wetrace.app.data.remote.RemoteMediaUploader
import com.wetrace.app.util.Formatters
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 轻量流式 XLSX 生成器（OOXML + inlineStr），不依赖 POI，适合在手机上导出数十万条消息。
 * 工作表：
 *  1. 聊天记录（必要时自动续分为「聊天记录 2」「聊天记录 3」…）：会话 / 发送时间 / 发送者 / 方向 / 消息类型 / 内容 / 媒体预览
 *  2. 会话概览：会话名称 / 类型 / 消息数 / 最后消息时间 / 最后消息
 *
 * 导出内容不设数据量上限：
 *  - 单工作表超过 Excel 行数上限（1,048,576 行）时自动拆分为多个工作表，不丢失消息；
 *  - 单条文本超过 Excel 单元格上限（32,767 字符）时按换行/字符边界续写到后续行（「媒体预览」列标注「（内容续）」）；
 *  - 内嵌图片（图片缩略图、视频封面、表情包、应用消息缩略图）不限制数量，按内容去重后写入 xl/media。
 *
 * Excel 无法在单元格内播放音频 / 视频，因此：
 *  - 图片缩略图、视频封面、表情包、应用消息缩略图直接内嵌到“媒体预览”列（drawing + xl/media）；
 *  - 配置了媒体服务器时，语音 / 视频原文件上传后把“内容”列做成超链接，可点击在浏览器中播放；
 *  - 文件、链接、文本等消息保持原有文本内容。
 * 所有媒体字节通过 [MediaRepository] 只读获取，不修改微信目录。
 */
class XlsxExporter(
    private val mediaRepository: MediaRepository? = null,
    private val remote: RemoteMediaUploader? = null,
) : ChatExporter {
    override suspend fun write(
        database: ChatDatabase,
        conversations: List<ExportConversation>,
        filter: MessageFilter,
        generatedAt: Long,
        output: OutputStream,
        onProgress: (done: Int, total: Int) -> Unit,
    ): ExportResult {
        val total = conversations.sumOf { it.messageCount }
        val mediaStore = ExportMediaStore(mediaRepository, remote)
        val state = WorkbookState()
        val zip = ZipOutputStream(BufferedOutputStream(output, 64 * 1024))
        try {
            putText(zip, "xl/styles.xml", STYLES_XML)

            var done = 0
            var currentSheet: DataSheet? = null
            var currentWriter: BufferedWriter? = null

            fun closeSheet() {
                val sheet = currentSheet ?: return
                val writer = currentWriter ?: return
                writer.write("</sheetData>")
                writer.write("<autoFilter ref=\"A1:G${(sheet.rowIndex - 1).coerceAtLeast(1)}\"/>")
                if (sheet.hyperlinks.isNotEmpty()) {
                    writer.write("<hyperlinks>")
                    for (link in sheet.hyperlinks) {
                        writer.write(
                            "<hyperlink ref=\"${link.ref}\" r:id=\"${link.relId}\" display=\"${ExportSupport.xmlEscape(link.display)}\"/>",
                        )
                    }
                    writer.write("</hyperlinks>")
                }
                writer.write("<drawing r:id=\"rId1\"/>")
                writer.write("</worksheet>")
                writer.flush()
                zip.closeEntry()
                putText(zip, "xl/drawings/drawing${sheet.index}.xml", buildDrawingXml(sheet))
                putText(zip, "xl/drawings/_rels/drawing${sheet.index}.xml.rels", buildDrawingRels(sheet))
                putText(zip, "xl/worksheets/_rels/sheet${sheet.index}.xml.rels", buildSheetRels(sheet))
                currentSheet = null
                currentWriter = null
            }

            fun openSheet() {
                closeSheet()
                val index = state.sheets.size + 1
                val sheet = DataSheet(index = index, name = if (index == 1) "聊天记录" else "聊天记录 $index")
                state.sheets += sheet
                zip.putNextEntry(ZipEntry("xl/worksheets/sheet${sheet.index}.xml"))
                val writer = BufferedWriter(OutputStreamWriter(zip, Charsets.UTF_8), 64 * 1024)
                writer.write(XML_DECLARATION)
                writer.write("<worksheet xmlns=\"$MAIN_NS\" xmlns:r=\"$REL_NS\">")
                writer.write(FROZEN_VIEW)
                writer.write("<sheetFormatPr defaultRowHeight=\"18\"/>")
                writer.write(COLS_XML)
                writer.write("<sheetData>")
                writeRow(
                    writer,
                    1,
                    listOf(
                        XlsxCell("会话", 1),
                        XlsxCell("发送时间", 1),
                        XlsxCell("发送者", 1),
                        XlsxCell("方向", 1),
                        XlsxCell("消息类型", 1),
                        XlsxCell("内容", 1),
                        XlsxCell("媒体预览", 1),
                    ),
                    height = 26.0,
                    sheet = sheet,
                )
                sheet.rowIndex = 2
                currentSheet = sheet
                currentWriter = writer
            }

            openSheet()
            for (conversation in conversations) {
                currentCoroutineContext().ensureActive()
                database.forEachMessageAwait(conversation.talker, filter, generatedAt) { message ->
                    val chunks = ExportSupport.splitCellChunks(message.text)
                    var sheet = currentSheet!!
                    // 单工作表达到 Excel 行数上限前自动续分到新工作表，保证一条消息的续行不被拆散。
                    if (sheet.rowIndex > 2 && sheet.rowIndex + chunks.size - 1 > MAX_ROWS_PER_SHEET) {
                        openSheet()
                        sheet = currentSheet!!
                    }
                    val writer = currentWriter!!
                    val media = resolveMessageMedia(message, mediaStore, state, sheet)
                    chunks.forEachIndexed { chunkIndex, chunk ->
                        val cells = if (chunkIndex == 0) {
                            listOf(
                                XlsxCell(conversation.displayName),
                                XlsxCell(Formatters.formatExportDateTime(message.timestamp)),
                                XlsxCell(message.senderName),
                                XlsxCell(ExportSupport.directionLabel(message)),
                                XlsxCell(message.kind.label),
                                XlsxCell(chunk, style = 2, hyperlink = media.linkUrl),
                                XlsxCell(media.previewText, style = 2),
                            )
                        } else {
                            listOf(
                                XlsxCell(conversation.displayName),
                                XlsxCell(Formatters.formatExportDateTime(message.timestamp)),
                                XlsxCell(message.senderName),
                                XlsxCell(ExportSupport.directionLabel(message)),
                                XlsxCell(message.kind.label),
                                XlsxCell(chunk, style = 2),
                                XlsxCell(CONTINUATION_NOTE, style = 2),
                            )
                        }
                        var height = rowHeightFor(chunk)
                        val image = media.image
                        if (chunkIndex == 0 && image != null) {
                            height = max(height, image.heightPx * 0.75 + 6.0)
                        }
                        writeRow(writer, sheet.rowIndex, cells, height = height, sheet = sheet)
                        if (chunkIndex == 0 && image != null && media.sheetRelId != null) {
                            appendAnchor(sheet, sheet.rowIndex, media.sheetRelId, image, "媒体预览")
                        }
                        sheet.rowIndex++
                    }
                    done++
                    if (done % 25 == 0) {
                        currentCoroutineContext().ensureActive()
                        onProgress(done, total)
                    }
                }
                onProgress(done, total)
            }
            closeSheet()

            // ---------------------------------------------------------------- 会话概览工作表
            val overviewIndex = state.sheets.size + 1
            zip.putNextEntry(ZipEntry("xl/worksheets/sheet$overviewIndex.xml"))
            val overview = BufferedWriter(OutputStreamWriter(zip, Charsets.UTF_8), 64 * 1024)
            overview.write(XML_DECLARATION)
            overview.write("<worksheet xmlns=\"$MAIN_NS\">")
            overview.write("<dimension ref=\"A1:E${conversations.size + 1}\"/>")
            overview.write(FROZEN_VIEW)
            overview.write("<sheetFormatPr defaultRowHeight=\"18\"/>")
            overview.write("<cols><col min=\"1\" max=\"1\" width=\"28\" customWidth=\"1\"/><col min=\"2\" max=\"2\" width=\"10\" customWidth=\"1\"/><col min=\"3\" max=\"3\" width=\"12\" customWidth=\"1\"/><col min=\"4\" max=\"4\" width=\"22\" customWidth=\"1\"/><col min=\"5\" max=\"5\" width=\"64\" customWidth=\"1\"/></cols>")
            overview.write("<sheetData>")
            writeRow(
                overview,
                1,
                listOf(
                    XlsxCell("会话名称", 1),
                    XlsxCell("类型", 1),
                    XlsxCell("消息数", 1),
                    XlsxCell("最后消息时间", 1),
                    XlsxCell("最后消息", 1),
                ),
                height = 26.0,
                sheet = null,
            )
            conversations.forEachIndexed { index, conversation ->
                writeRow(
                    overview,
                    index + 2,
                    listOf(
                        XlsxCell(conversation.displayName),
                        XlsxCell(if (conversation.isGroup) "群聊" else "单聊"),
                        XlsxCell(conversation.messageCount.toString(), numeric = true),
                        XlsxCell(Formatters.formatExportDateTime(conversation.lastTimestamp)),
                        XlsxCell(conversation.lastPreview, style = 2),
                    ),
                    height = rowHeightFor(conversation.lastPreview),
                    sheet = null,
                )
            }
            overview.write("</sheetData>")
            overview.write("<autoFilter ref=\"A1:E${(conversations.size + 1).coerceAtLeast(1)}\"/>")
            overview.write("</worksheet>")
            overview.flush()
            zip.closeEntry()

            for (image in state.mediaFiles) {
                putBytes(zip, "xl/media/${image.mediaName}", image.bytes)
            }
            // OPC 包内条目顺序不影响读取（Excel / WPS / openpyxl 均按关系与中央目录解析），
            // 因此把需要预先知道工作表数量的工作簿级文件放在最后写出。
            putText(zip, "[Content_Types].xml", buildContentTypes(state, overviewIndex))
            putText(zip, "_rels/.rels", ROOT_RELS)
            putText(zip, "xl/workbook.xml", buildWorkbookXml(state, overviewIndex))
            putText(zip, "xl/_rels/workbook.xml.rels", buildWorkbookRels(overviewIndex))
            onProgress(done, total)
            return ExportResult(messageCount = done, conversationCount = conversations.size)
        } finally {
            runCatching { zip.finish() }
            runCatching { zip.close() }
        }
    }

    // ------------------------------------------------------------------ 消息媒体解析

    private class MessageMedia(
        val image: EmbeddedImage? = null,
        val sheetRelId: String? = null,
        val previewText: String = "",
        val linkUrl: String? = null,
    )

    private suspend fun resolveMessageMedia(
        message: ChatMessage,
        mediaStore: ExportMediaStore,
        state: WorkbookState,
        sheet: DataSheet,
    ): MessageMedia = when (message.kind) {
        MessageKind.IMAGE -> {
            val hash = message.image?.hash?.trim().orEmpty()
            val key = "image:$hash"
            val bytes = if (hash.isNotEmpty()) mediaStore.imageBytes(hash) else null
            val image = if (bytes != null) addImage(state, sheet, key, bytes) else null
            if (image != null) {
                MessageMedia(image = image, sheetRelId = sheet.imageRels[key])
            } else {
                val w = message.image?.width ?: 0
                val h = message.image?.height ?: 0
                val caption = if (w > 0 && h > 0) "图片 ${w}×${h}" else "图片"
                MessageMedia(previewText = caption)
            }
        }
        MessageKind.VIDEO -> {
            val fileName = message.video?.fileName?.trim().orEmpty()
            val key = "video:$fileName"
            val coverBytes = if (fileName.isNotEmpty()) mediaStore.videoCoverBytes(fileName) else null
            val image = if (coverBytes != null) addImage(state, sheet, key, coverBytes) else null
            val linkUrl = if (fileName.isNotEmpty()) mediaStore.uploadVideoFile(fileName) else null
            val seconds = message.video?.durationSeconds ?: 0
            val caption = buildString {
                append("视频")
                if (seconds > 0) append(" ${seconds}″")
                if (linkUrl != null) append(" · 可点击播放")
                if (image == null && coverBytes != null) append(" · 封面缺失")
            }
            MessageMedia(
                image = image,
                sheetRelId = sheet.imageRels[key],
                previewText = if (image != null) "" else caption,
                linkUrl = linkUrl,
            )
        }
        MessageKind.STICKER -> {
            val md5 = message.sticker?.md5?.trim().orEmpty()
            val key = "sticker:$md5"
            val bytes = if (md5.isNotEmpty()) mediaStore.stickerBytes(md5, message.sticker?.remoteUrls.orEmpty()) else null
            val image = if (bytes != null) addImage(state, sheet, key, bytes) else null
            val caption = if (image != null) "" else "表情"
            MessageMedia(image = image, sheetRelId = sheet.imageRels[key], previewText = caption)
        }
        MessageKind.APP, MessageKind.FILE, MessageKind.LINK -> {
            val thumbHash = message.app?.thumbHash?.trim().orEmpty()
            val key = "image:$thumbHash"
            val bytes = if (thumbHash.isNotEmpty()) mediaStore.imageBytes(thumbHash) else null
            val image = if (bytes != null) addImage(state, sheet, key, bytes) else null
            val caption = when {
                image != null || thumbHash.isEmpty() -> ""
                else -> "缩略图缺失"
            }
            MessageMedia(image = image, sheetRelId = sheet.imageRels[key], previewText = caption)
        }
        MessageKind.VOICE -> {
            val fileName = message.voice?.fileName?.trim().orEmpty()
            val linkUrl = if (fileName.isNotEmpty()) mediaStore.uploadVoice(fileName) else null
            val seconds = message.voice?.durationSeconds ?: 0
            val caption = buildString {
                append("语音")
                if (seconds > 0) append(" ${seconds}″")
                if (linkUrl != null) append(" · 可点击播放")
            }
            MessageMedia(previewText = caption, linkUrl = linkUrl)
        }
        else -> MessageMedia()
    }

    // ------------------------------------------------------------------ 内嵌图片（不限制数量）

    private fun addImage(state: WorkbookState, sheet: DataSheet, key: String, bytes: ByteArray): EmbeddedImage? {
        state.images[key]?.let { image ->
            ensureSheetRel(sheet, key, image)
            return image
        }
        val prepared = prepareImage(bytes) ?: return null
        val (data, extension) = prepared
        val mediaName = "image${state.nextImageNumber++}.$extension"
        val (widthPx, heightPx) = scaledSize(data)
        val image = EmbeddedImage(
            mediaName = mediaName,
            bytes = data,
            extension = extension,
            widthPx = widthPx,
            heightPx = heightPx,
        )
        state.images[key] = image
        state.mediaFiles += image
        ensureSheetRel(sheet, key, image)
        return image
    }

    /** 为当前工作表登记图片关系（同一图片在不同工作表中各自拥有独立的 rId）。 */
    private fun ensureSheetRel(sheet: DataSheet, key: String, image: EmbeddedImage): String {
        sheet.imageRels[key]?.let { return it }
        val relId = "rId${sheet.nextDrawingRel++}"
        sheet.imageRels[key] = relId
        sheet.drawingRels += relId to "../media/${image.mediaName}"
        return relId
    }

    /** Excel 只稳定支持 PNG / JPEG / GIF；WebP、BMP 等其他格式先解码再转成 PNG。 */
    private fun prepareImage(bytes: ByteArray): Pair<ByteArray, String>? {
        if (bytes.isEmpty()) return null
        when (ExportMediaStore.detectImageMime(bytes)) {
            "image/png" -> return bytes to "png"
            "image/jpeg" -> return bytes to "jpeg"
            "image/gif" -> return bytes to "gif"
        }
        val bitmap = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() ?: return null
        val png = try {
            ByteArrayOutputStream().use { out ->
                if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) out.toByteArray() else null
            }
        } finally {
            bitmap.recycle()
        }
        return png?.takeIf { it.isNotEmpty() }?.let { it to "png" }
    }

    private fun scaledSize(bytes: ByteArray): Pair<Int, Int> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }
        var width = options.outWidth
        var height = options.outHeight
        if (width <= 0 || height <= 0) {
            width = 96
            height = 72
        }
        val scale = min(
            1.0,
            min(MAX_IMAGE_WIDTH_PX.toDouble() / width, MAX_IMAGE_HEIGHT_PX.toDouble() / height),
        )
        val scaledWidth = (width * scale).toInt().coerceAtLeast(1)
        val scaledHeight = (height * scale).toInt().coerceAtLeast(1)
        return scaledWidth to scaledHeight
    }

    private fun appendAnchor(sheet: DataSheet, rowIndex: Int, relId: String, image: EmbeddedImage, alt: String) {
        val picId = sheet.nextPicId++
        val cx = image.widthPx * EMU_PER_PX
        val cy = image.heightPx * EMU_PER_PX
        val row = rowIndex - 1
        sheet.drawingAnchors
            .append("<xdr:oneCellAnchor>")
            .append("<xdr:from><xdr:col>6</xdr:col><xdr:colOff>19050</xdr:colOff><xdr:row>")
            .append(row)
            .append("</xdr:row><xdr:rowOff>19050</xdr:rowOff></xdr:from>")
            .append("<xdr:ext cx=\"$cx\" cy=\"$cy\"/>")
            .append("<xdr:pic><xdr:nvPicPr><xdr:cNvPr id=\"$picId\" name=\"图片 $picId\" descr=\"")
            .append(ExportSupport.xmlEscape(alt))
            .append("\"/><xdr:cNvPicPr><a:picLocks noChangeAspect=\"1\"/></xdr:cNvPicPr></xdr:nvPicPr>")
            .append("<xdr:blipFill><a:blip r:embed=\"$relId\"/><a:stretch><a:fillRect/></a:stretch></xdr:blipFill>")
            .append("<xdr:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"$cx\" cy=\"$cy\"/></a:xfrm>")
            .append("<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></xdr:spPr></xdr:pic>")
            .append("<xdr:clientData/></xdr:oneCellAnchor>")
    }

    private fun buildDrawingXml(sheet: DataSheet): String = buildString {
        append(XML_DECLARATION)
        append("<xdr:wsDr xmlns:xdr=\"http://schemas.openxmlformats.org/drawingml/2006/spreadsheetDrawing\" ")
        append("xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" ")
        append("xmlns:r=\"$REL_NS\">")
        append(sheet.drawingAnchors)
        append("</xdr:wsDr>")
    }

    private fun buildDrawingRels(sheet: DataSheet): String = buildString {
        append(XML_DECLARATION)
        append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">")
        for ((relId, target) in sheet.drawingRels) {
            append("<Relationship Id=\"$relId\" Type=\"$IMAGE_REL_TYPE\" Target=\"$target\"/>")
        }
        append("</Relationships>")
    }

    private fun buildSheetRels(sheet: DataSheet): String = buildString {
        append(XML_DECLARATION)
        append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">")
        append("<Relationship Id=\"rId1\" Type=\"$DRAWING_REL_TYPE\" Target=\"../drawings/drawing${sheet.index}.xml\"/>")
        for (link in sheet.hyperlinks) {
            append("<Relationship Id=\"${link.relId}\" Type=\"$HYPERLINK_REL_TYPE\" Target=\"")
            append(ExportSupport.xmlEscape(link.target))
            append("\" TargetMode=\"External\"/>")
        }
        append("</Relationships>")
    }

    // ------------------------------------------------------------------ 工作簿级 XML

    private fun buildContentTypes(state: WorkbookState, overviewIndex: Int): String = buildString {
        append(XML_DECLARATION)
        append("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">")
        append("<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>")
        append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>")
        append("<Default Extension=\"png\" ContentType=\"image/png\"/>")
        append("<Default Extension=\"jpeg\" ContentType=\"image/jpeg\"/>")
        append("<Default Extension=\"gif\" ContentType=\"image/gif\"/>")
        append("<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>")
        for (sheet in state.sheets) {
            append("<Override PartName=\"/xl/worksheets/sheet${sheet.index}.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>")
            append("<Override PartName=\"/xl/drawings/drawing${sheet.index}.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.drawing+xml\"/>")
        }
        append("<Override PartName=\"/xl/worksheets/sheet$overviewIndex.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>")
        append("<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>")
        append("</Types>")
    }

    private fun buildWorkbookXml(state: WorkbookState, overviewIndex: Int): String = buildString {
        append(XML_DECLARATION)
        append("<workbook xmlns=\"$MAIN_NS\" xmlns:r=\"$REL_NS\"><sheets>")
        state.sheets.forEachIndexed { index, sheet ->
            append("<sheet name=\"${ExportSupport.xmlEscape(sheet.name)}\" sheetId=\"${index + 1}\" r:id=\"rId${index + 1}\"/>")
        }
        append("<sheet name=\"会话概览\" sheetId=\"$overviewIndex\" r:id=\"rId$overviewIndex\"/>")
        append("</sheets></workbook>")
    }

    private fun buildWorkbookRels(overviewIndex: Int): String = buildString {
        append(XML_DECLARATION)
        append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">")
        for (index in 1..overviewIndex) {
            append("<Relationship Id=\"rId$index\" Type=\"$WORKSHEET_REL_TYPE\" Target=\"worksheets/sheet$index.xml\"/>")
        }
        append("<Relationship Id=\"rId${overviewIndex + 1}\" Type=\"$STYLES_REL_TYPE\" Target=\"styles.xml\"/>")
        append("</Relationships>")
    }

    // ------------------------------------------------------------------ 基础写入

    private fun putText(zip: ZipOutputStream, name: String, text: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(text.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun putBytes(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun writeRow(
        writer: BufferedWriter,
        rowIndex: Int,
        cells: List<XlsxCell>,
        height: Double? = null,
        sheet: DataSheet? = null,
    ) {
        writer.write("<row r=\"$rowIndex\"")
        if (height != null) {
            writer.write(" ht=\"${String.format(Locale.US, "%.1f", height)}\" customHeight=\"1\"")
        }
        writer.write(">")
        cells.forEachIndexed { index, cell ->
            val ref = columnLetter(index) + rowIndex
            val hyperlink = cell.hyperlink
            val style = if (hyperlink != null) HYPERLINK_STYLE else cell.style
            if (cell.numeric) {
                writer.write("<c r=\"$ref\" s=\"$style\"><v>${cell.text.filter { it.isDigit() || it == '-' || it == '.' }}</v></c>")
            } else {
                val safe = ExportSupport.xmlEscape(ExportSupport.sanitizeXmlText(cell.text))
                writer.write("<c r=\"$ref\" t=\"inlineStr\" s=\"$style\"><is><t xml:space=\"preserve\">$safe</t></is></c>")
                if (hyperlink != null && sheet != null) {
                    val relId = "rId${sheet.nextSheetRel++}"
                    val display = ExportSupport.singleLinePreview(
                        ExportSupport.sanitizeXmlText(cell.text).ifBlank { "打开媒体" },
                        80,
                    )
                    sheet.hyperlinks += HyperlinkEntry(relId, ref, hyperlink, display)
                }
            }
        }
        writer.write("</row>")
    }

    private fun rowHeightFor(text: String): Double {
        val lines = text.split('\n')
        val wrapped = lines.sumOf { line ->
            ceil(line.length.coerceAtLeast(1) / 38.0).toInt().coerceAtMost(24)
        }
        // Excel 单行最大行高 409pt（约 24 行），尽量完整展示长文本。
        val totalLines = wrapped.coerceIn(1, 24)
        return min(totalLines * 16.5 + 5.0, 409.0)
    }

    private fun columnLetter(index: Int): String {
        var value = index
        val builder = StringBuilder()
        while (value >= 0) {
            builder.append(('A'.code + value % 26).toChar())
            value = value / 26 - 1
        }
        return builder.reverse().toString()
    }

    private data class XlsxCell(
        val text: String,
        val style: Int = 0,
        val numeric: Boolean = false,
        val hyperlink: String? = null,
    )

    private class EmbeddedImage(
        val mediaName: String,
        val bytes: ByteArray,
        val extension: String,
        val widthPx: Int,
        val heightPx: Int,
    )

    private class HyperlinkEntry(
        val relId: String,
        val ref: String,
        val target: String,
        val display: String,
    )

    private class DataSheet(
        val index: Int,
        val name: String,
    ) {
        var rowIndex = 2
        val imageRels = HashMap<String, String>()
        val drawingRels = ArrayList<Pair<String, String>>()
        val drawingAnchors = StringBuilder()
        val hyperlinks = ArrayList<HyperlinkEntry>()
        var nextPicId = 2
        var nextDrawingRel = 1
        /** rId1 固定留给 drawing，超链接从 rId2 开始。 */
        var nextSheetRel = 2
    }

    private class WorkbookState {
        val images = LinkedHashMap<String, EmbeddedImage>()
        val mediaFiles = ArrayList<EmbeddedImage>()
        val sheets = ArrayList<DataSheet>()
        var nextImageNumber = 1
    }

    companion object {
        /** Excel 单工作表最大行数（含表头），超出自动续分到新工作表。 */
        private const val MAX_ROWS_PER_SHEET = 1_048_576
        private const val CONTINUATION_NOTE = "（内容续）"
        private const val MAX_IMAGE_WIDTH_PX = 120
        private const val MAX_IMAGE_HEIGHT_PX = 84
        private const val EMU_PER_PX = 9525
        private const val HYPERLINK_STYLE = 3
        private const val MAIN_NS = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        private const val REL_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        private const val WORKSHEET_REL_TYPE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet"
        private const val STYLES_REL_TYPE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles"
        private const val DRAWING_REL_TYPE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/drawing"
        private const val IMAGE_REL_TYPE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/image"
        private const val HYPERLINK_REL_TYPE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink"
        private const val XML_DECLARATION = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
        private const val FROZEN_VIEW = "<sheetViews><sheetView workbookViewId=\"0\"><pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/><selection pane=\"bottomLeft\" activeCell=\"A2\" sqref=\"A2\"/></sheetView></sheetViews>"
        private const val COLS_XML =
            "<cols><col min=\"1\" max=\"1\" width=\"24\" customWidth=\"1\"/>" +
                "<col min=\"2\" max=\"2\" width=\"21\" customWidth=\"1\"/>" +
                "<col min=\"3\" max=\"3\" width=\"18\" customWidth=\"1\"/>" +
                "<col min=\"4\" max=\"4\" width=\"8\" customWidth=\"1\"/>" +
                "<col min=\"5\" max=\"5\" width=\"12\" customWidth=\"1\"/>" +
                "<col min=\"6\" max=\"6\" width=\"76\" customWidth=\"1\"/>" +
                "<col min=\"7\" max=\"7\" width=\"19\" customWidth=\"1\"/></cols>"

        private const val ROOT_RELS = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>"""

        private const val STYLES_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="$MAIN_NS">
<fonts count="3">
<font><sz val="11"/><color rgb="FF1B2420"/><name val="Microsoft YaHei"/></font>
<font><b/><sz val="11"/><color rgb="FFFFFFFF"/><name val="Microsoft YaHei"/></font>
<font><u/><sz val="11"/><color rgb="FF0563C1"/><name val="Microsoft YaHei"/></font>
</fonts>
<fills count="3">
<fill><patternFill patternType="none"/></fill>
<fill><patternFill patternType="gray125"/></fill>
<fill><patternFill patternType="solid"><fgColor rgb="FF0F6B57"/><bgColor indexed="64"/></patternFill></fill>
</fills>
<borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>
<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
<cellXfs count="4">
<xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
<xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1" applyAlignment="1"><alignment horizontal="center" vertical="center"/></xf>
<xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0" applyAlignment="1"><alignment vertical="top" wrapText="1"/></xf>
<xf numFmtId="0" fontId="2" fillId="0" borderId="0" xfId="0" applyFont="1" applyAlignment="1"><alignment vertical="top" wrapText="1"/></xf>
</cellXfs>
<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>
</styleSheet>"""
    }
}
