package com.wetrace.app.data.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportSupportTest {
    @Test
    fun csvCellNeutralisesFormulaInjection() {
        assertEquals("'=SUM(A1:A3)", ExportSupport.csvCell("=SUM(A1:A3)"))
        assertEquals("'+1", ExportSupport.csvCell("+1"))
        assertEquals("'-1", ExportSupport.csvCell("-1"))
        assertEquals("'@cmd", ExportSupport.csvCell("@cmd"))
        assertFalse(ExportSupport.csvCell("=1+1").startsWith("="))
    }

    @Test
    fun csvCellEscapesQuotesCommasAndNewlines() {
        assertEquals("\"a,b\"", ExportSupport.csvCell("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", ExportSupport.csvCell("say \"hi\""))
        assertEquals("\"line1\nline2\"", ExportSupport.csvCell("line1\nline2"))
        assertEquals("plain", ExportSupport.csvCell("plain"))
        assertEquals("\" padded \"", ExportSupport.csvCell(" padded "))
    }

    @Test
    fun xmlEscapeHandlesAllSpecialCharacters() {
        assertEquals("&lt;a&gt; &amp; &quot;b&quot; &apos;c&apos;", ExportSupport.xmlEscape("<a> & \"b\" 'c'"))
        assertEquals(ExportSupport.xmlEscape("<x>"), ExportSupport.htmlEscape("<x>"))
    }

    @Test
    fun sanitizeXmlRemovesIllegalControlCharactersAndLimitsLength() {
        assertEquals("abc", ExportSupport.sanitizeXmlText("a\u0000b\u0008c"))
        assertEquals("a\tb\nc", ExportSupport.sanitizeXmlText("a\tb\nc"))
        val long = "字".repeat(40)
        val cut = ExportSupport.sanitizeXmlText(long, maxLength = 10)
        assertEquals(10, cut.codePointCount(0, cut.length))
        assertTrue(cut.endsWith("…"))
        val emoji = ExportSupport.sanitizeXmlText("😀".repeat(20), maxLength = 10)
        assertEquals(10, emoji.codePointCount(0, emoji.length))
    }

    @Test
    fun singleLinePreviewCollapsesWhitespaceAndTruncates() {
        assertEquals("a b c", ExportSupport.singleLinePreview(" a \n\t b   c "))
        assertEquals("12345…", ExportSupport.singleLinePreview("1234567890", maxLength = 5))
    }

    @Test
    fun cleanXmlTextKeepsFullContentWithoutTruncation() {
        val long = "长文本".repeat(50_000)
        assertEquals(long, ExportSupport.cleanXmlText(long))
        assertEquals("abc", ExportSupport.cleanXmlText("a\u0000b\u0001c"))
        assertEquals("a\tb\nc", ExportSupport.cleanXmlText("a\tb\nc"))
    }

    @Test
    fun splitCellChunksPreservesAllTextWithinExcelCellLimit() {
        val text = "第一行\n" + "字".repeat(80_000) + "😀".repeat(30_000)
        val chunks = ExportSupport.splitCellChunks(text)
        assertTrue(chunks.size >= 5)
        assertTrue(chunks.all { it.length <= 32_767 })
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.none { it.isNotEmpty() && Character.isHighSurrogate(it.last()) })
    }

    @Test
    fun splitCellChunksKeepsShortAndExactLengthTextIntact() {
        assertEquals(listOf(""), ExportSupport.splitCellChunks(""))
        assertEquals(listOf("hello"), ExportSupport.splitCellChunks("hello"))
        val exact = "a".repeat(32_767)
        assertEquals(listOf(exact), ExportSupport.splitCellChunks(exact))
        val over = "a".repeat(32_768)
        assertEquals(listOf("a".repeat(32_767), "a"), ExportSupport.splitCellChunks(over))
    }
}
