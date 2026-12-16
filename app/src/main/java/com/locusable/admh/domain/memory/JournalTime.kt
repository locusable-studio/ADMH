package com.locusable.admh.domain.memory

import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

internal val searchScopes = arrayOf("today", "yesterday", "day_before_yesterday", "this_week", "last_week",
    "this_month", "last_month", "recent_days", "recent_weeks", "all")

internal fun searchBounds(now: ZonedDateTime, scope: String, count: Int?, date: String, end: String): Pair<Long, Long> {
    require(scope.isBlank() || (date.isBlank() && end.isBlank())) { "相对范围和具体日期不能同时指定" }
    require(count == null || (scope in listOf("recent_days","recent_weeks") && count in 1..10000)) { "count 仅用于最近 N 天或周" }
    val today = now.toLocalDate()
    val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val month = today.withDayOfMonth(1)
    val stop = now.toInstant().toEpochMilli() + 1
    fun start(day: java.time.LocalDate) = day.atStartOfDay(now.zone).toInstant().toEpochMilli().coerceAtLeast(0)
    return when (scope) {
        "", "all" -> journalDateRange(date, end, now.zone).let { minOf(it.first, stop) to minOf(it.second, stop) }
        "today" -> start(today) to stop
        "yesterday" -> start(today.minusDays(1)) to start(today)
        "day_before_yesterday" -> start(today.minusDays(2)) to start(today.minusDays(1))
        "this_week" -> start(monday) to stop
        "last_week" -> start(monday.minusWeeks(1)) to start(monday)
        "this_month" -> start(month) to stop
        "last_month" -> start(month.minusMonths(1)) to start(month)
        "recent_days" -> start(today.minusDays((count ?: 3) - 1L)) to stop
        "recent_weeks" -> start(today.minusDays((count ?: 3) * 7L - 1)) to stop
        else -> throw IllegalArgumentException("无法识别时间范围")
    }
}

internal fun resolveJournalTime(base: ZonedDateTime, date: String, days: Int?, clock: String, minutes: Int?): String {
    require(minutes == null || (date.isBlank() && days == null && clock.isBlank())) { "相对分钟不能和日期或钟点混用" }
    if (minutes != null) return base.plusMinutes(minutes.toLong()).toOffsetDateTime().toString()
    require(date.isBlank() || days == null) { "日期和相对天数只能选一项" }
    val day = if (date.isBlank()) base.toLocalDate().plusDays(days?.toLong() ?: 0L)
        else java.time.Instant.ofEpochMilli(journalDateRange(date,"",base.zone).first).atZone(base.zone).toLocalDate()
    if (clock.isBlank()) return day.toString()
    val local = day.atTime(runCatching { LocalTime.parse(clock) }.getOrNull()
        ?: throw IllegalArgumentException("钟点须为 24 小时制 HH:mm"))
    val offset = base.zone.rules.getValidOffsets(local).singleOrNull()
    require(offset != null) { "受夏令时影响，该钟点不存在或不唯一" }
    return local.atOffset(offset).toString()
}
