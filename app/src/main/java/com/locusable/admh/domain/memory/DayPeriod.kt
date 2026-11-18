package com.locusable.admh.domain.memory

import java.time.Instant
import java.time.ZoneId

internal enum class DayPeriod {
    EARLY_MORNING, MORNING, NOON, AFTERNOON, EVENING;

    companion object {
        fun at(at: Long, zone: ZoneId): DayPeriod = when (Instant.ofEpochMilli(at).atZone(zone).hour) {
            in 0..5 -> EARLY_MORNING
            in 6..11 -> MORNING
            in 12..13 -> NOON
            in 14..17 -> AFTERNOON
            else -> EVENING
        }
    }
}
