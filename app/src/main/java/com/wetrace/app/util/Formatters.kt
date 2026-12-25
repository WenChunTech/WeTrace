package com.wetrace.app.util

import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object Formatters {
    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val locale = Locale.CHINA
    private val clockFormatter = DateTimeFormatter.ofPattern("HH:mm", locale)
    private val fullDateFormatter = DateTimeFormatter.ofPattern("yyyy年M月d日", locale)
    private val fullDateWeekFormatter = DateTimeFormatter.ofPattern("yyyy年M月d日 EEEE", locale)
    private val dateTimeFormatter = DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm", locale)
    private val exportDateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", locale)
    private val fileStampFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", locale)

    /** 微信 Android 库中的 timestamp 为秒；个别版本可能为毫秒，这里统一为毫秒。 */
    fun toEpochMillis(raw: Long): Long = when {
        raw <= 0L -> 0L
        raw < 100_000_000_000L -> raw * 1000L
        else -> raw
    }

    fun toSeconds(millis: Long): Long = millis / 1000L

    fun formatClock(millis: Long): String = clockFormatter.format(Instant.ofEpochMilli(millis).atZone(zone))

    fun formatListTime(millis: Long, now: Long = System.currentTimeMillis()): String {
        val date = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val yesterday = today.minusDays(1)
        return when {
            date == today -> clockFormatter.format(Instant.ofEpochMilli(millis).atZone(zone))
            date == yesterday -> "昨天"
            date.year == today.year -> "${date.monthValue}月${date.dayOfMonth}日"
            else -> "${date.year}/${date.monthValue}/${date.dayOfMonth}"
        }
    }

    fun formatDayLabel(millis: Long, now: Long = System.currentTimeMillis()): String {
        val date = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return when {
            date == today -> "今天"
            date == today.minusDays(1) -> "昨天"
            date.year == today.year -> "${date.monthValue}月${date.dayOfMonth}日"
            else -> fullDateFormatter.format(date)
        }
    }

    fun formatDayFull(millis: Long): String =
        fullDateWeekFormatter.format(Instant.ofEpochMilli(millis).atZone(zone))

    fun formatDateTime(millis: Long): String = dateTimeFormatter.format(Instant.ofEpochMilli(millis).atZone(zone))

    fun formatExportDateTime(millis: Long): String =
        exportDateTimeFormatter.format(Instant.ofEpochMilli(millis).atZone(zone))

    fun formatImportTime(millis: Long): String = dateTimeFormatter.format(Instant.ofEpochMilli(millis).atZone(zone))

    fun fileStamp(millis: Long = System.currentTimeMillis()): String =
        fileStampFormatter.format(Instant.ofEpochMilli(millis).atZone(zone))

    fun formatRange(startMillis: Long?, endMillis: Long?): String {
        if (startMillis == null || endMillis == null) return "暂无消息"
        val start = Instant.ofEpochMilli(startMillis).atZone(zone).toLocalDate()
        val end = Instant.ofEpochMilli(endMillis).atZone(zone).toLocalDate()
        return if (start.year == end.year) {
            "${start.year}年${start.monthValue}月${start.dayOfMonth}日 – ${end.monthValue}月${end.dayOfMonth}日"
        } else {
            "${fullDateFormatter.format(start)} – ${fullDateFormatter.format(end)}"
        }
    }

    fun formatCount(count: Int): String = NumberFormat.getIntegerInstance(locale).format(count)

    /** 未读角标文案：超过 99 显示 99+。 */
    fun formatBadgeCount(count: Int): String = when {
        count <= 0 -> ""
        count > 99 -> "99+"
        else -> count.toString()
    }

    fun formatBytes(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
        bytes >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
        bytes >= 1L shl 10 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    fun dayKey(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
}
