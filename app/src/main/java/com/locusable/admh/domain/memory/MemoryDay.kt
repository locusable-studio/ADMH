package com.locusable.admh.domain.memory

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

private val SUMMARY_TIME = LocalTime.of(23, 30)

internal data class MemoryDay(val date: LocalDate, val zone: ZoneId) {
    val start: Long get() = date.atStartOfDay(zone).toInstant().toEpochMilli()
    val end: Long get() = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val summaryCutoff: Long get() = date.atTime(SUMMARY_TIME).atZone(zone).toInstant().toEpochMilli()
    fun contains(at: Long) = at >= start && at < end
}
