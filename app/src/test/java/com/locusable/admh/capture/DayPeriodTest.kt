package com.locusable.admh.capture

import com.locusable.admh.domain.memory.DayPeriod
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class DayPeriodTest {
    @Test fun localTimeBoundariesProduceBroadPeriods() {
        val zone = ZoneId.of("Asia/Shanghai")
        val examples = listOf("00:00" to DayPeriod.EARLY_MORNING, "05:59" to DayPeriod.EARLY_MORNING,
            "06:00" to DayPeriod.MORNING, "11:59" to DayPeriod.MORNING,
            "12:00" to DayPeriod.NOON, "13:59" to DayPeriod.NOON,
            "14:00" to DayPeriod.AFTERNOON, "17:59" to DayPeriod.AFTERNOON,
            "18:00" to DayPeriod.EVENING, "23:59" to DayPeriod.EVENING)
        for ((time, expected) in examples) {
            val at = LocalDateTime.parse("2026-11-18T$time").atZone(zone).toInstant().toEpochMilli()
            assertEquals(expected, DayPeriod.at(at, zone))
        }
    }

    @Test fun highlightUsesTheSummaryTimezone() {
        val shanghai = ZoneId.of("Asia/Shanghai")
        val at = LocalDateTime.parse("2026-11-18T13:00").atZone(shanghai).toInstant().toEpochMilli()
        assertEquals(DayPeriod.NOON, DayPeriod.at(at, shanghai))
        assertEquals(DayPeriod.EARLY_MORNING, DayPeriod.at(at, ZoneId.of("UTC")))
    }
}
