package com.locusable.admh

import com.locusable.admh.ui.memory.formatChatDay
import com.locusable.admh.ui.memory.formatClock
import com.locusable.admh.ui.memory.formatDateHeading
import com.locusable.admh.ui.memory.formatDayTime
import com.locusable.admh.ui.memory.formatTranscriptTime
import com.locusable.admh.ui.memory.weekdayLabels
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JournalFormatTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val at = LocalDate.of(2026, 12, 17).atTime(10, 2).atZone(zone).toInstant().toEpochMilli()

    @Test fun chineseDatesUseCompactConsistentPatterns() {
        assertEquals("12月17日", formatDateHeading(LocalDate.of(2026, 12, 17), expanded = false))
        assertEquals("2026年12月", formatDateHeading(LocalDate.of(2026, 12, 17), expanded = true))
        assertEquals("10:02", formatClock(at, zone))
        assertEquals("12月17日 10:02", formatDayTime(at, dot = false, zone = zone))
        assertEquals("12月17日 · 10:02", formatDayTime(at, dot = true, zone = zone))
        val today = LocalDate.now(zone)
        val todayAt = today.atTime(10, 2).atZone(zone).toInstant().toEpochMilli()
        assertTrue(formatChatDay(todayAt, zone).startsWith("${today.monthValue}月${today.dayOfMonth}日 周"))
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
