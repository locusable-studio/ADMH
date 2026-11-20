package com.locusable.admh.domain.usage

import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TokenUsageTest {
    @Test fun formatsLargeCountsWithoutLongDigitStrings() {
        assertEquals("999", compactTokenCount(999, Locale.ENGLISH))
        assertEquals("12.4K", compactTokenCount(12_400, Locale.ENGLISH))
        assertEquals("1M", compactTokenCount(999_950, Locale.ENGLISH))
        assertEquals("1.2M", compactTokenCount(1_234_567, Locale.ENGLISH))
    }

    @Test fun periodsUseCalendarBoundariesAndLocalMidnight() {
        val date = LocalDate.of(2026, 11, 20)
        assertEquals(TokenUsageRange(date.minusDays(1), date), TokenUsagePeriod.DAY.range(date, 1))
        assertEquals(TokenUsageRange(LocalDate.of(2026, 11, 16), LocalDate.of(2026, 11, 23)),
            TokenUsagePeriod.WEEK.range(date, 0))
        assertEquals(TokenUsageRange(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 11, 1)),
            TokenUsagePeriod.MONTH.range(date, 1))
        assertEquals(TokenUsageRange(LocalDate.of(2026, 1, 1), LocalDate.of(2027, 1, 1)),
            TokenUsagePeriod.YEAR.range(date, 0))
        assertNull(TokenUsagePeriod.ALL.range(date, 0))
        val springForward = LocalDate.of(2026, 3, 8)
        val (start, end) = checkNotNull(TokenUsagePeriod.DAY.range(springForward, 0)).bounds(ZoneId.of("America/New_York"))
        assertEquals(23 * 3_600_000L, end.toLong() - start.toLong())
    }
}
