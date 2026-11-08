package com.locusable.cuip.reminders

import org.junit.Assert.*
import org.junit.Test
import java.time.*

class ReminderDefaultsTest {
    private val now = ZonedDateTime.parse("2026-11-08T14:00:00+08:00[Asia/Shanghai]")
    @Test fun missingDateRollsForwardButExplicitPastDateDoesNot() {
        val defaults = ReminderDefaults(minuteOfDay = 9 * 60 + 30)
        assertEquals(now.toLocalDate().plusDays(1).atTime(9, 30).atZone(now.zone).toInstant().toEpochMilli(), defaults.resolve(now, null, null))
        assertTrue(defaults.resolve(now, now.toLocalDate(), null) < now.toInstant().toEpochMilli())
    }
    @Test fun tomorrowAndExplicitTimeAreHonored() {
        val defaults = ReminderDefaults(DefaultReminderDay.TOMORROW, 8 * 60)
        assertEquals(now.toLocalDate().plusDays(1).atTime(18, 0).atZone(now.zone).toInstant().toEpochMilli(), defaults.resolve(now, null, LocalTime.of(18, 0)))
        assertEquals(now.toLocalDate().atTime(18, 0).atZone(now.zone).toInstant().toEpochMilli(), defaults.resolve(now, now.toLocalDate(), LocalTime.of(18, 0)))
    }
    @Test fun nonexistentDaylightSavingTimeMovesToValidLocalTime() {
        val reference = ZonedDateTime.parse("2026-03-08T00:00:00-05:00[America/New_York]")
        val resolved = Instant.ofEpochMilli(ReminderDefaults(minuteOfDay = 150).resolve(reference, null, null)).atZone(reference.zone)
        assertEquals(LocalTime.of(3, 30), resolved.toLocalTime())
    }
}
