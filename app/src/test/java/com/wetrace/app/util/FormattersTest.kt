package com.wetrace.app.util

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

class FormattersTest {
    @Test
    fun normalisesSecondsAndMilliseconds() {
        assertEquals(0L, Formatters.toEpochMillis(0L))
        assertEquals(1_700_000_000_000L, Formatters.toEpochMillis(1_700_000_000L))
        assertEquals(1_700_000_000_000L, Formatters.toEpochMillis(1_700_000_000_000L))
    }

    @Test
    fun formatsListTimeRelativeToNow() {
        val original = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"))
            val zone = ZoneId.of("Asia/Shanghai")
            fun millis(text: String) = ZonedDateTime.parse(text).withZoneSameInstant(zone).toInstant().toEpochMilli()
            val now = millis("2025-12-22T09:05:00+08:00")
            val today = millis("2025-12-22T09:05:00+08:00")
            val yesterday = millis("2025-12-21T20:00:00+08:00")
            val earlier = millis("2025-12-12T08:00:00+08:00")
            assertEquals("09:05", Formatters.formatListTime(today, now))
            assertEquals("昨天", Formatters.formatListTime(yesterday, now))
            assertEquals("12月12日", Formatters.formatListTime(earlier, now))
        } finally {
            TimeZone.setDefault(original)
        }
    }

    @Test
    fun formatsBytesAndCounts() {
        assertEquals("512 B", Formatters.formatBytes(512))
        assertEquals("1.5 KB", Formatters.formatBytes(1536))
        assertEquals("1,234,567", Formatters.formatCount(1234567))
    }

    @Test
    fun formatsUnreadBadgeCounts() {
        assertEquals("", Formatters.formatBadgeCount(0))
        assertEquals("1", Formatters.formatBadgeCount(1))
        assertEquals("99", Formatters.formatBadgeCount(99))
        assertEquals("99+", Formatters.formatBadgeCount(100))
        assertEquals("99+", Formatters.formatBadgeCount(3882))
    }
}
