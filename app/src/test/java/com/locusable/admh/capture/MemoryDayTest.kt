package com.locusable.admh.capture

import com.locusable.admh.domain.memory.MemoryDay

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class MemoryDayTest {
    @Test fun dayBoundsRespectLocalMidnightAndExcludeNextDay() {
        val day=MemoryDay(LocalDate.parse("2026-11-16"),ZoneId.of("Asia/Shanghai"))
        assertEquals("2026-11-15T16:00:00Z",java.time.Instant.ofEpochMilli(day.start).toString())
        assertTrue(day.contains(day.start))
        assertTrue(day.contains(day.end-1))
        assertFalse(day.contains(day.start-1))
        assertFalse(day.contains(day.end))
    }
    @Test fun daylightSavingDaysAreNotAssumedToLast24Hours() {
        val zone=ZoneId.of("America/New_York")
        val spring=MemoryDay(LocalDate.parse("2026-03-08"),zone)
        val autumn=MemoryDay(LocalDate.parse("2026-11-01"),zone)
        assertEquals(23*3600_000L,spring.end-spring.start)
        assertEquals(25*3600_000L,autumn.end-autumn.start)
    }
}
