package com.locusable.admh

import com.locusable.admh.ui.memory.formatChatDay
import com.locusable.admh.ui.memory.formatClock
import com.locusable.admh.ui.memory.calendarGridStart
import com.locusable.admh.ui.memory.calendarWeeks
import com.locusable.admh.ui.memory.formatCalendarMonth
import com.locusable.admh.ui.memory.formatSelectedDay
import com.locusable.admh.ui.memory.formatDayTime
import com.locusable.admh.ui.memory.formatTranscriptTime
import com.locusable.admh.ui.memory.weekdayLabels
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JournalFormatTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val at = LocalDate.of(2026, 12, 17).atTime(10, 2).atZone(zone).toInstant().toEpochMilli()

    @Test fun chineseDatesUseCompactConsistentPatterns() {
        val date = LocalDate.of(2026, 12, 17)
        assertEquals("12月17日", formatSelectedDay(date, date))
        assertEquals("2026年12月", formatCalendarMonth(YearMonth.from(date)))
        assertEquals("10:02", formatClock(at, zone))
        assertEquals("12月17日 10:02", formatDayTime(at, dot = false, zone = zone))
        assertEquals("12月17日 · 10:02", formatDayTime(at, dot = true, zone = zone))
        val today = LocalDate.now(zone)
        val todayAt = today.atTime(10, 2).atZone(zone).toInstant().toEpochMilli()
        assertTrue(formatChatDay(todayAt, zone).startsWith("${today.monthValue}月${today.dayOfMonth}日 周"))
    }

    @Test fun selectedDateKeepsTheYearWhenBrowsingPastYears() {
        val today = LocalDate.of(2027, 1, 1)
        val previous = today.minusDays(1)
        assertEquals("2026年12月31日", formatSelectedDay(previous, today, Locale.CHINA))
        assertEquals("Dec 31, 2026", formatSelectedDay(previous, today, Locale.US))
        assertEquals("Jan 1", formatSelectedDay(today, today, Locale.US))
        assertEquals("Dec 2026", formatCalendarMonth(YearMonth.from(previous), Locale.US))
    }

    @Test fun calendarOnlyBuildsWeeksIntersectingTheMonth() {
        assertEquals(4, calendarWeeks(YearMonth.of(2021, 2), Locale.CHINA).size)
        assertEquals(5, calendarWeeks(YearMonth.of(2026, 12), Locale.CHINA).size)
        assertEquals(6, calendarWeeks(YearMonth.of(2026, 3), Locale.CHINA).size)
    }

    @Test fun monthGridUsesLocalWeekStartsAcrossYearAndLeapDayBoundaries() {
        val january = YearMonth.of(2024, 1)
        assertEquals(LocalDate.of(2024, 1, 1), calendarGridStart(january, Locale.CHINA))
        assertEquals(LocalDate.of(2023, 12, 31), calendarGridStart(january, Locale.US))
        for (locale in listOf(Locale.CHINA, Locale.US)) {
            for (offset in 0L..47L) {
                val month = january.plusMonths(offset)
                val first = calendarGridStart(month, locale)
                assertTrue(month.atDay(1) in first..first.plusDays(6))
                val weeks = calendarWeeks(month, locale)
                assertTrue(weeks.all { week -> week.size == 7 && week.any { YearMonth.from(it) == month } })
                assertEquals(List(weeks.size * 7) { first.plusDays(it.toLong()) }, weeks.flatten())
                assertTrue(month.atEndOfMonth() in weeks.last())
            }
        }
    }

    @Test fun distinguishTranscriptSegmentsWithinAMinuteWithoutChangingJournalTimes() {
        assertEquals("10:02:07", formatTranscriptTime(at + 7_500, false, zone))
        assertEquals("10:02:59", formatTranscriptTime(at + 59_999, false, zone))
        assertEquals("12月17日 · 10:03:00", formatTranscriptTime(at + 60_000, true, zone))
        assertEquals("10:02", formatClock(at + 7_500, zone))
    }

    @Test fun englishWeekdayLabelsAreNotAmbiguousNarrowLetters() {
        val labels = weekdayLabels(Locale.US)
        assertEquals(7, labels.values.toSet().size)
        assertEquals("Tue", labels.getValue(DayOfWeek.TUESDAY))
        assertEquals("Sun", labels.getValue(DayOfWeek.SUNDAY))
    }
}
