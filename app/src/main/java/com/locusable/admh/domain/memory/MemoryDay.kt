package com.locusable.admh.domain.memory

import java.time.LocalDate
import java.time.ZoneId

internal data class MemoryDay(val date: LocalDate, val zone: ZoneId) {
    val start: Long get() = date.atStartOfDay(zone).toInstant().toEpochMilli()
    val end: Long get() = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    fun contains(at: Long) = at >= start && at < end
}
