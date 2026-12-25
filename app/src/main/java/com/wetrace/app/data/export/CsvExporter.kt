package com.wetrace.app.data.export

import com.wetrace.app.data.db.ChatDatabase
import com.wetrace.app.data.model.ExportConversation
import com.wetrace.app.data.model.MessageFilter
import com.wetrace.app.util.Formatters
import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter

/** 流式导出 UTF-8（带 BOM）CSV。 */
class CsvExporter : ChatExporter {
    override suspend fun write(
        database: ChatDatabase,
        conversations: List<ExportConversation>,
        filter: MessageFilter,
        generatedAt: Long,
        output: OutputStream,
        onProgress: (done: Int, total: Int) -> Unit,
    ): ExportResult {
        val writer = BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8), 64 * 1024)
        writer.write('\uFEFF'.code)
        writer.write("会话,发送时间,发送者,方向,消息类型,内容\r\n")
        var count = 0
        ExportSupport.stream(database, conversations, filter, generatedAt, onProgress) { conversation, message ->
            val cells = listOf(
                conversation.displayName,
                Formatters.formatExportDateTime(message.timestamp),
                message.senderName,
                ExportSupport.directionLabel(message),
                message.kind.label,
                message.text,
            )
            writer.write(cells.joinToString(",") { ExportSupport.csvCell(it) })
            writer.write("\r\n")
            count++
        }
        writer.flush()
        return ExportResult(messageCount = count, conversationCount = conversations.size)
    }
}
