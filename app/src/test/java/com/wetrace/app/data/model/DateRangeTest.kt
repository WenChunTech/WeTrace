package com.wetrace.app.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class DateRangeTest {
    private val zone: ZoneId = ZoneId.systemDefault()

    @Test
    fun presetsHaveNoUpperBoundAndAllIsUnbounded() {
        assertNull(DateRange.ALL.startMillis(1_800_000_000_000L))
        assertNull(DateRange.ALL.endMillisExclusive())
        DateRange.PRESETS.forEach { preset ->
            assertNull("${preset.key} 不应有上界", preset.endMillisExclusive())
        }
        assertTrue(DateRange.ALL.isAll)
        assertFalse(DateRange.LAST_WEEK.isCustom)
    }

    @Test
    fun rollingPresetsSubtractCalendarWeeksAndMonths() {
        // 2026-12-23 12:00（本地时区）作为基准时间
        val now = LocalDate.of(2026, 12, 23).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        fun expected(date: LocalDate): Long = date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(expected(LocalDate.of(2026, 12, 16)), DateRange.LAST_WEEK.startMillis(now))
        assertEquals(expected(LocalDate.of(2026, 11, 23)), DateRange.LAST_MONTH.startMillis(now))
        assertEquals(expected(LocalDate.of(2026, 9, 23)), DateRange.LAST_3_MONTHS.startMillis(now))
        assertEquals(expected(LocalDate.of(2026, 6, 23)), DateRange.LAST_6_MONTHS.startMillis(now))
    }

    @Test
    fun rollingPresetHandlesMonthEndAndYearBoundary() {
        val now = LocalDate.of(2026, 3, 31).atTime(8, 30).atZone(zone).toInstant().toEpochMilli()
        // 2026-03-31 往前一个月为 2026-02-28（自动收敛到当月最后一天）
        val monthStart = DateRange.LAST_MONTH.startMillis(now)!!
        assertEquals(LocalDate.of(2026, 2, 28), java.time.Instant.ofEpochMilli(monthStart).atZone(zone).toLocalDate())
        // 2026-01-15 往前半年为 2025-07-15
        val jan = LocalDate.of(2026, 1, 15).atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
        val halfYear = DateRange.LAST_6_MONTHS.startMillis(jan)!!
        assertEquals(LocalDate.of(2025, 7, 15), java.time.Instant.ofEpochMilli(halfYear).atZone(zone).toLocalDate())
    }

    @Test
    fun customRangeCoversWholeLocalDays() {
        val start = LocalDate.of(2026, 10, 1)
        val end = LocalDate.of(2026, 10, 30)
        val range = DateRange.custom(start, end)
        assertEquals(DateRange.KEY_CUSTOM, range.key)
        assertEquals("2026年10月1日 – 10月30日", range.label)
        assertEquals(start.atStartOfDay(zone).toInstant().toEpochMilli(), range.startMillis())
        assertEquals(
            end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),
            range.endMillisExclusive(),
        )
        assertTrue(range.isCustom)
        assertFalse(range.isAll)
    }

    @Test
    fun customRangeSwapsReversedDatesAndFormatsSingleDay() {
        val single = DateRange.custom(LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 5))
        assertEquals("2026年10月5日", single.label)
        val reversed = DateRange.custom(LocalDate.of(2026, 10, 30), LocalDate.of(2026, 10, 1))
        assertEquals("2026年10月1日 – 10月30日", reversed.label)
        assertEquals(LocalDate.of(2026, 10, 1), reversed.startDate)
        assertEquals(LocalDate.of(2026, 10, 30), reversed.endDate)
    }

    @Test
    fun customRangeAcrossYearsIncludesBothYears() {
        val range = DateRange.custom(LocalDate.of(2025, 12, 20), LocalDate.of(2026, 1, 5))
        assertEquals("2025年12月20日 – 2026年1月5日", range.label)
    }

    @Test
    fun fromKeyRestoresSavedRangeAndFallsBackToAll() {
        val range = DateRange.custom(LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31))
        val restored = DateRange.fromKey(range.key, range.startDate.toString(), range.endDate.toString())
        assertEquals(range, restored)
        assertEquals(DateRange.LAST_WEEK, DateRange.fromKey(DateRange.KEY_LAST_WEEK, "", ""))
        assertEquals(DateRange.LAST_MONTH, DateRange.fromKey(DateRange.KEY_LAST_MONTH, "", ""))
        assertEquals(DateRange.LAST_3_MONTHS, DateRange.fromKey(DateRange.KEY_LAST_3_MONTHS, "", ""))
        assertEquals(DateRange.LAST_6_MONTHS, DateRange.fromKey(DateRange.KEY_LAST_6_MONTHS, "", ""))
        assertEquals(DateRange.THIS_YEAR, DateRange.fromKey(DateRange.KEY_THIS_YEAR, "", ""))
        // 旧版本保存的“近 7 天 / 近 30 天”映射到新的预设
        assertEquals(DateRange.LAST_WEEK, DateRange.fromKey("LAST_7_DAYS", "", ""))
        assertEquals(DateRange.LAST_MONTH, DateRange.fromKey("LAST_30_DAYS", "", ""))
        assertEquals(DateRange.ALL, DateRange.fromKey(DateRange.KEY_CUSTOM, "bad", "bad"))
        assertEquals(DateRange.ALL, DateRange.fromKey(null, null, null))
    }

    @Test
    fun thisYearStartsAtFirstDayOfYear() {
        val now = LocalDate.of(2026, 6, 15).atStartOfDay(zone).toInstant().toEpochMilli()
        val start = DateRange.THIS_YEAR.startMillis(now)
        assertEquals(
            LocalDate.of(2026, 1, 1).atStartOfDay(zone).toInstant().toEpochMilli(),
            start,
        )
    }

    @Test
    fun presetListContainsOnlyShortcuts() {
        assertEquals(
            listOf(
                DateRange.ALL,
                DateRange.LAST_WEEK,
                DateRange.LAST_MONTH,
                DateRange.LAST_3_MONTHS,
                DateRange.LAST_6_MONTHS,
                DateRange.THIS_YEAR,
            ),
            DateRange.PRESETS,
        )
        assertEquals(
            listOf("全部时间", "近一周", "近一个月", "近三个月", "近半年", "今年"),
            DateRange.PRESETS.map { it.label },
        )
    }
}
