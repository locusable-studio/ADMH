package com.locusable.admh.domain.memory

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId


internal data class MemoryDay(val date: LocalDate, val zone: ZoneId) {
    val start: Long get() = date.atStartOfDay(zone).toInstant().toEpochMilli()
    val end: Long get() = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val summaryTime get() = date.atTime(23, 30).atZone(zone)
    fun contains(at: Long) = at >= start && at < end
}

// Organization, short replies and reviews must all use the same [start, end) interval.
internal fun journalInterval(at: Long, zone: ZoneId = ZoneId.systemDefault()): Pair<Long, Long> {
    val day = MemoryDay(Instant.ofEpochMilli(at).atZone(zone).toLocalDate(),zone)
    val boundary = day.summaryTime.toInstant().toEpochMilli()
    return if (at < boundary) day.start to boundary else boundary to day.end
}

internal fun journalDateRange(date: String, endDate: String, zone: ZoneId): Pair<Long, Long> {
    if (date.isBlank() && endDate.isBlank()) return 0L to Long.MAX_VALUE
    fun parse(value: String) = try {
        LocalDate.parse(value.trim()).also { require(it.year in 1..9999) { "年份超出范围" } }
    } catch (_: java.time.format.DateTimeParseException) {
        throw IllegalArgumentException("请填写 YYYY-MM-DD 格式的日期，查多天时同时填写 date 和 end_date")
    }
    val first = parse(date)
    val last = if (endDate.isBlank()) first else parse(endDate)
    require(!last.isBefore(first)) { "end_date 不能早于 date" }
    return MemoryDay(first, zone).start to MemoryDay(last, zone).end
}
