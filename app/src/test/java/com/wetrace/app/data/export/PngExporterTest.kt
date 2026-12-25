package com.wetrace.app.data.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PngExporterTest {
    @Test
    fun shortTextIsNotSplit() {
        val text = "你好，世界"
        assertEquals(listOf(text), PngExporter.splitTextChunks(text, 1200))
    }

    @Test
    fun longTextSplitsOnSentenceBoundaryWithoutLosingCharacters() {
        val sentence = "这是一句用于测试长文本拆分的话。"
        val text = sentence.repeat(200)
        val chunks = PngExporter.splitTextChunks(text, 200)
        assertTrue(chunks.size > 1)
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.all { it.length <= 200 })
        assertTrue(chunks.dropLast(1).all { it.endsWith("。") })
    }

    @Test
    fun splitDoesNotBreakBuiltInEmojiToken() {
        val text = "a".repeat(190) + "[微笑]" + "b".repeat(50)
        val chunks = PngExporter.splitTextChunks(text, 200)
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.any { it.contains("[微笑]") })
        assertTrue(chunks.all { it.length <= 200 })
    }

    @Test
    fun longTextWithoutPunctuationStillSplitsCompletely() {
        val text = "x".repeat(3000)
        val chunks = PngExporter.splitTextChunks(text, 1200)
        assertEquals(3, chunks.size)
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.all { it.length <= 1200 })
    }
}
