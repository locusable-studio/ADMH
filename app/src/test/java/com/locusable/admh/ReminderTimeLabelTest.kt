package com.locusable.admh

import com.locusable.admh.ui.cards.formatReminderTime
import java.time.OffsetDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class ReminderTimeLabelTest {
    private fun time(value: String) = OffsetDateTime.parse(value).toInstant().toEpochMilli()
    private val zone = ZoneId.of("Asia/Shanghai")
    @Test fun readableDatesAndYearBoundary() {
        val now = time("2026-01-01T12:00:00+08:00")
        assertEquals("今日 14时05分", formatReminderTime(time("2026-01-01T14:05:00+08:00"), now, zone))
        assertEquals("明日 9时00分", formatReminderTime(time("2026-01-02T09:00:00+08:00"), now, zone))
        assertEquals("1月8日 9时30分", formatReminderTime(time("2026-01-08T09:30:00+08:00"), now, zone))
        assertEquals("2027年2月3日 9时30分", formatReminderTime(time("2027-02-03T09:30:00+08:00"), now, zone))
        assertEquals("明日 0时05分", formatReminderTime(time("2027-01-01T00:05:00+08:00"), time("2026-12-31T23:59:00+08:00"), zone))
        assertEquals("今日 0时05分", formatReminderTime(time("2027-01-01T00:05:00+08:00"), time("2027-01-01T00:00:00+08:00"), zone))
    }
}
