package com.wetrace.app.data.export

import com.wetrace.app.data.db.ChatDatabase
import com.wetrace.app.data.model.ChatMessage
import com.wetrace.app.data.model.ExportConversation
import com.wetrace.app.data.model.MessageFilter
import com.wetrace.app.data.model.MessageKind
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.OutputStream

data class ExportResult(
    val messageCount: Int,
    val conversationCount: Int,
    val remoteSummary: String = "",
)

class ExportException(message: String) : Exception(message)

interface ChatExporter {
    suspend fun write(
        database: ChatDatabase,
        conversations: List<ExportConversation>,
        filter: MessageFilter,
        generatedAt: Long,
        output: OutputStream,
        onProgress: (done: Int, total: Int) -> Unit,
    ): ExportResult
}

object ExportSupport {
    private const val MAX_XML_CELL_LENGTH = 32_767

    /** 移除 XML 1.0 不允许的控制字符，不限制长度（用于 HTML / SVG 等无单元格长度限制的格式）。 */
    fun cleanXmlText(value: String): String = buildString(value.length) {
        var index = 0
        while (index < value.length) {
            val codePoint = value.codePointAt(index)
            val valid = codePoint == 0x9 || codePoint == 0xA || codePoint == 0xD ||
                (codePoint in 0x20..0xD7FF) || (codePoint in 0xE000..0xFFFD) || (codePoint in 0x10000..0x10FFFF)
            if (valid) appendCodePoint(codePoint)
            index += Character.charCount(codePoint)
        }
    }

    /** 移除 XML 1.0 不允许的控制字符，并限制单元格长度（默认 Excel 单元格 32767 字符上限）。 */
    fun sanitizeXmlText(value: String, maxLength: Int = MAX_XML_CELL_LENGTH): String {
        val cleaned = cleanXmlText(value)
        if (cleaned.codePointCount(0, cleaned.length) <= maxLength) return cleaned
        val end = cleaned.offsetByCodePoints(0, maxLength - 1)
        return cleaned.substring(0, end) + "…"
    }

    /**
     * 按 Excel 单元格上限把长文本拆成多块（不丢字），用于超长消息续写到后续行。
     * 优先在换行符处切分，其次按字符硬切，且不会拆开代理对（emoji 等）。
     */
    fun splitCellChunks(value: String, maxLength: Int = MAX_XML_CELL_LENGTH): List<String> {
        if (value.isEmpty()) return listOf("")
        if (value.length <= maxLength) return listOf(value)
        val chunks = ArrayList<String>()
        var start = 0
        while (start < value.length) {
            var end = minOf(start + maxLength, value.length)
            if (end < value.length && Character.isHighSurrogate(value[end - 1]) && Character.isLowSurrogate(value[end])) {
                end--
            }
            if (end < value.length) {
                val newline = value.lastIndexOf('\n', end - 1)
                if (newline >= start + maxLength / 2) end = newline + 1
            }
            if (end <= start) end = minOf(start + maxLength, value.length)
            chunks += value.substring(start, end)
            start = end
        }
        return chunks
    }

    fun xmlEscape(value: String): String = buildString(value.length + 16) {
        for (ch in value) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }

    fun htmlEscape(value: String): String = xmlEscape(value)

    /** RFC 4180 转义，并对以公式字符开头的单元格加单引号，避免 CSV 公式注入。 */
    fun csvCell(raw: String): String {
        var value = raw.replace("\u0000", "")
        if (value.isNotEmpty()) {
            val first = value.first()
            if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
                value = "'$value"
            }
        }
        val needsQuotes = value.any { it == ',' || it == '"' || it == '\n' || it == '\r' } ||
            value.firstOrNull()?.isWhitespace() == true || value.lastOrNull()?.isWhitespace() == true
        if (!needsQuotes) return value
        return "\"" + value.replace("\"", "\"\"") + "\""
    }

    fun directionLabel(message: ChatMessage): String = when {
        message.kind == MessageKind.SYSTEM -> "系统"
        message.isSend -> "我"
        else -> "对方"
    }

    fun singleLinePreview(text: String, maxLength: Int = 120): String {
        val oneLine = text.replace(Regex("\\s+"), " ").trim()
        return if (oneLine.length <= maxLength) oneLine else oneLine.take(maxLength) + "…"
    }

    /** 依次遍历各会话的消息，定期汇报进度并响应协程取消。 */
    suspend fun stream(
        database: ChatDatabase,
        conversations: List<ExportConversation>,
        filter: MessageFilter,
        now: Long,
        onProgress: (done: Int, total: Int) -> Unit,
        block: (ExportConversation, ChatMessage) -> Unit,
    ): Int {
        val total = conversations.sumOf { it.messageCount }
        var done = 0
        for (conversation in conversations) {
            currentCoroutineContext().ensureActive()
            database.forEachMessage(conversation.talker, filter, now) { message ->
                block(conversation, message)
                done++
                if (done % 25 == 0) onProgress(done, total)
            }
            onProgress(done, total)
        }
        onProgress(done, total)
        return done
    }
}
