package com.locusable.admh

import com.locusable.admh.domain.memory.journalDateRange
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class JournalDateRangeTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    @Test fun emptyFilterAndLocalMidnight() {
        assertEquals(0L to Long.MAX_VALUE, journalDateRange("", "", zone))
        val start = Instant.parse("2026-12-15T16:00:00Z").toEpochMilli()
        assertEquals(start to start + 86400000L, journalDateRange("2026-12-16", "", zone))
        assertEquals(start to start + 172800000L, journalDateRange("2026-12-16", "2026-12-17", zone))
    }

    @Test fun daylightSavingDay() {
        val (start, end) = journalDateRange("2026-03-08", "", ZoneId.of("America/New_York"))
        assertEquals(23L * 3600000L, end - start)
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidDate() { journalDateRange("2026-02-30", "", zone) }

    @Test(expected = IllegalArgumentException::class)
    fun reversedRange() { journalDateRange("2026-12-16", "2026-12-15", zone) }
}
