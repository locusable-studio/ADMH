package com.locusable.admh

import com.locusable.admh.domain.memory.*
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class JournalTimeTest {
    private val base = ZonedDateTime.parse("2026-12-16T23:45:00+08:00[Asia/Shanghai]")
    private fun start(day: String) = java.time.LocalDate.parse(day).atStartOfDay(base.zone).toInstant().toEpochMilli()

    @Test fun calendarBoundaries() {
        assertEquals(start("2026-12-15") to start("2026-12-16"),searchBounds(base,"2026-12-15"))
        assertEquals(start("2026-12-07") to start("2026-12-14"),searchBounds(base,"2026-12-07","2026-12-13"))
        assertEquals(base.toInstant().toEpochMilli()+1,searchBounds(base,"2026-12-16","2026-12-20").second)
        val ny = base.withZoneSameInstant(java.time.ZoneId.of("America/New_York"))
        val (from,until) = searchBounds(ny,"2026-03-08")
        assertEquals(23L*3600000,until-from)
    }

    @Test fun sourceRelativeTimeDoesNotInventClockOrRollForward() {
        assertEquals("2026-12-17T00:15+08:00",resolveJournalTime(base,"",null,"",30))
        assertEquals("2026-12-17",resolveJournalTime(base,"",1,"",null))
        assertEquals("2026-12-16T21:00+08:00",resolveJournalTime(base,"",0,"21:00",null))
        assertEquals("2026-12-17T08:00+08:00",resolveJournalTime(base,"",1,"08:00",null))
    }

    @Test fun rejectsAmbiguousOrMissingLocalClock() {
        val ny = base.withZoneSameInstant(java.time.ZoneId.of("America/New_York"))
        assertThrows(IllegalArgumentException::class.java) { resolveJournalTime(ny,"2026-03-08",null,"02:30",null) }
        assertThrows(IllegalArgumentException::class.java) { resolveJournalTime(ny,"2026-11-01",null,"01:30",null) }
    }

    @Test fun rejectsIncompleteOrReversedRanges() {
        assertThrows(IllegalArgumentException::class.java) { searchBounds(base,"","2026-01-01") }
        assertThrows(IllegalArgumentException::class.java) { searchBounds(base,"2026-12-16","2026-12-14") }
    }
}
