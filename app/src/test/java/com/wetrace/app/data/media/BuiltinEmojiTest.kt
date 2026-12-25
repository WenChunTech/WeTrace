package com.wetrace.app.data.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltinEmojiTest {
    private val catalog = EmojiCatalog(
        mapOf(
            "[微笑]" to EmojiRef(EmojiSource.QQ, "0.wxam"),
            "[裂开]" to EmojiRef(EmojiSource.NEWEMOJI, "2_02.png"),
            "[666]" to EmojiRef(EmojiSource.NEWEMOJI, "2_03.png"),
            "/::)" to EmojiRef(EmojiSource.ANIM, "Smile.wxam"),
        ),
    )

    @Test
    fun splitKeepsPlainTextAndMatchesInlineEmoji() {
        val parts = catalog.split("好嘞，下午见！[庆祝][捂脸]")
        // [庆祝]/[捂脸] 不在本测试映射表内，应原样保留在文本里
        assertEquals(listOf(EmojiSegment.Text("好嘞，下午见！[庆祝][捂脸]")), parts)

        val hit = catalog.split("收到[微笑]了")
        assertEquals(
            listOf(
                EmojiSegment.Text("收到"),
                EmojiSegment.Emoji("[微笑]", EmojiRef(EmojiSource.QQ, "0.wxam")),
                EmojiSegment.Text("了"),
            ),
            hit,
        )
    }

    @Test
    fun splitHandlesAdjacentAndTrailingEmoji() {
        val parts = catalog.split("[666][666][666]")
        assertEquals(3, parts.size)
        assertTrue(parts.all { it is EmojiSegment.Emoji && it.token == "[666]" })

        val mixed = catalog.split("[微笑]hi[裂开]")
        assertEquals(
            listOf(
                EmojiSegment.Emoji("[微笑]", EmojiRef(EmojiSource.QQ, "0.wxam")),
                EmojiSegment.Text("hi"),
                EmojiSegment.Emoji("[裂开]", EmojiRef(EmojiSource.NEWEMOJI, "2_02.png")),
            ),
            mixed,
        )
    }

    @Test
    fun splitMatchesLegacyAnimCode() {
        val parts = catalog.split("早/::)呀")
        assertEquals(
            listOf(
                EmojiSegment.Text("早"),
                EmojiSegment.Emoji("/::)", EmojiRef(EmojiSource.ANIM, "Smile.wxam")),
                EmojiSegment.Text("呀"),
            ),
            parts,
        )
    }

    @Test
    fun splitPrefersLongerTokenWhenPrefixesOverlap() {
        val overlapping = EmojiCatalog(
            mapOf(
                "[微" to EmojiRef(EmojiSource.QQ, "1.wxam"),
                "[微笑]" to EmojiRef(EmojiSource.QQ, "0.wxam"),
            ),
        )
        assertEquals(
            listOf(EmojiSegment.Emoji("[微笑]", EmojiRef(EmojiSource.QQ, "0.wxam"))),
            overlapping.split("[微笑]"),
        )
    }

    @Test
    fun splitReturnsSingleTextWhenEmptyOrUnmapped() {
        assertEquals(listOf(EmojiSegment.Text("")), catalog.split(""))
        assertEquals(listOf(EmojiSegment.Text("纯文本")), catalog.split("纯文本"))
        assertTrue(EmojiCatalog(emptyMap()).isEmpty)
    }

    @Test
    fun parseNewEmojiConfigReadsCdataAndPlainValues() {
        val xml = """
            <emojiconfig>
              <emoji>
                <key><![CDATA[[666]]]></key>
                <cn-value><![CDATA[[666]]]></cn-value>
                <qq-value><![CDATA[[666]]]></qq-value>
                <en-value><![CDATA[[Awesome]]]></en-value>
                <fileName>2_03.png</fileName>
              </emoji>
              <emoji>
                <cn-value>[裂开]</cn-value>
                <fileName>2_02.png</fileName>
              </emoji>
              <emoji>
                <cn-value><![CDATA[[坏数据]]]></cn-value>
                <fileName></fileName>
              </emoji>
            </emojiconfig>
        """.trimIndent()
        val map = BuiltinEmojiCatalog.parseNewEmojiConfig(xml)
        assertEquals("2_03.png", map["[666]"])
        assertEquals("2_03.png", map["[Awesome]"])
        assertEquals("2_02.png", map["[裂开]"])
        assertFalse(map.containsKey("[坏数据]"))
        assertTrue(BuiltinEmojiCatalog.parseNewEmojiConfig(null).isEmpty())
        assertTrue(BuiltinEmojiCatalog.parseNewEmojiConfig("  ").isEmpty())
    }

    @Test
    fun parseAnimConfigKeepsOnlyLegacyCodesAndTokens() {
        val xml = """
            <emoji>
              <item>
                <key><![CDATA[/::)]]></key>
                <animFile><![CDATA[Smile.wxam]]></animFile>
              </item>
              <item>
                <key><![CDATA[[Packet]]]></key>
                <animFile><![CDATA[Packet.wxam]]></animFile>
              </item>
              <item>
                <key>plain</key>
                <animFile>Ignored.wxam</animFile>
              </item>
              <item>
                <key><![CDATA[/::D]]></key>
                <animFile></animFile>
              </item>
            </emoji>
        """.trimIndent()
        val map = BuiltinEmojiCatalog.parseAnimConfig(xml)
        assertEquals(mapOf("/::)" to "Smile.wxam", "[Packet]" to "Packet.wxam"), map)
        assertTrue(BuiltinEmojiCatalog.parseAnimConfig(null).isEmpty())
    }

    @Test
    fun buildMergesSourcesWithNewEmojiTakingPriority() {
        val newXml = """
            <emoji>
              <cn-value><![CDATA[[微笑]]]></cn-value>
              <fileName>2_99.png</fileName>
            </emoji>
        """.trimIndent()
        val animXml = """
            <item>
              <key><![CDATA[/::)]]></key>
              <animFile>Smile.wxam</animFile>
            </item>
        """.trimIndent()
        val built = BuiltinEmojiCatalog.build(newXml, animXml)
        // 经典中文名默认映射到 qqemoji/<index>.wxam，但新版配置中的同名表情优先
        assertEquals(EmojiRef(EmojiSource.NEWEMOJI, "2_99.png"), built.tokens["[微笑]"])
        assertEquals(EmojiRef(EmojiSource.QQ, "1.wxam"), built.tokens["[撇嘴]"])
        assertEquals(EmojiRef(EmojiSource.ANIM, "Smile.wxam"), built.tokens["/::)"])
        // 经典中文名共 106 个（[微笑] 被新版覆盖、数量不变），再加 1 个经典代码映射
        assertEquals(107, built.tokens.size)
    }
}
