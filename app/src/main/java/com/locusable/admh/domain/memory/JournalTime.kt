package com.locusable.admh.domain.memory

import java.time.LocalTime
import java.time.ZonedDateTime

internal fun searchBounds(now: ZonedDateTime, date: String = "", end: String = ""): Pair<Long, Long> {
    val (start, until) = journalDateRange(date,end,now.zone)
    val stop = now.toInstant().toEpochMilli() + 1
    return start.coerceIn(0,stop) to until.coerceIn(0,stop)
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
