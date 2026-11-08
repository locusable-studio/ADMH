package com.locusable.cuip.reminders

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

internal enum class DefaultReminderDay(val label: String) {
    NEXT("最近一次（今天已过则明天）"), TOMORROW("明天")
}

internal data class ReminderDefaults(val day: DefaultReminderDay = DefaultReminderDay.NEXT, val minuteOfDay: Int = 720) {
    val time: LocalTime get() = LocalTime.of(minuteOfDay / 60, minuteOfDay % 60)
    fun resolve(reference: ZonedDateTime, explicitDate: LocalDate?, explicitTime: LocalTime?): Long {
        val time = explicitTime ?: this.time
        val date = explicitDate ?: reference.toLocalDate().plusDays(if (day == DefaultReminderDay.TOMORROW) 1 else 0)
        val candidate = date.atTime(time).atZone(reference.zone)
        return (if (explicitDate == null && day == DefaultReminderDay.NEXT && !candidate.isAfter(reference)) candidate.plusDays(1) else candidate)
            .toInstant().toEpochMilli()
    }
}
