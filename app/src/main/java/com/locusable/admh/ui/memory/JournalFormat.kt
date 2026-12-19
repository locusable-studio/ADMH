package com.locusable.admh.ui.memory

import com.locusable.admh.AppLanguage
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale

private fun datePattern(locale: Locale, zh: String, other: String) = if (locale.language == "zh") zh else other

private fun formatter(pattern: String, locale: Locale = AppLanguage.locale()) =
    DateTimeFormatter.ofPattern(pattern, locale)

private val clockFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

internal fun formatClock(at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    Instant.ofEpochMilli(at).atZone(zone).format(clockFormat)

internal fun formatTranscriptTime(at: Long, includeDate: Boolean, zone: ZoneId = ZoneId.systemDefault()): String {
    val locale = AppLanguage.locale()
    val moment = Instant.ofEpochMilli(at).atZone(zone)
    val clock = moment.format(formatter("HH:mm:ss",locale))
    return if (includeDate) formatSelectedDay(moment.toLocalDate(), LocalDate.now(zone), locale) + " · " + clock else clock
}

internal fun formatDayTime(at: Long, dot: Boolean = false, zone: ZoneId = ZoneId.systemDefault()): String {
    val locale = AppLanguage.locale()
    val date = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    val separator = if (dot) " · " else datePattern(locale," ",", ")
    return formatSelectedDay(date, LocalDate.now(zone), locale) + separator + formatClock(at,zone)
}

internal fun formatSelectedDay(date: LocalDate, today: LocalDate, locale: Locale = AppLanguage.locale()): String {
    val pattern = if (date.year == today.year) datePattern(locale, "M月d日", "MMM d")
        else datePattern(locale, "yyyy年M月d日", "MMM d, yyyy")
    return date.format(formatter(pattern, locale))
}

internal fun formatCalendarMonth(month: YearMonth, locale: Locale = AppLanguage.locale()): String =
    month.format(formatter(datePattern(locale, "yyyy年M月", "MMM yyyy"), locale))

internal fun calendarGridStart(month: YearMonth, locale: Locale): LocalDate {
    val first = if (locale.language == "zh") DayOfWeek.MONDAY else WeekFields.of(locale).firstDayOfWeek
    return month.atDay(1).with(TemporalAdjusters.previousOrSame(first))
}

internal fun calendarWeeks(month: YearMonth, locale: Locale): List<List<LocalDate>> {
    val start = calendarGridStart(month, locale)
    val rows = (month.atEndOfMonth().toEpochDay() - start.toEpochDay()) / 7 + 1
    return List(rows.toInt()) { week -> List(7) { start.plusDays(week * 7L + it) } }
}

internal fun formatSummaryDate(date: LocalDate): String {
    val locale = AppLanguage.locale()
    return date.format(formatter(datePattern(locale, "M月d日 · yyyy", "MMM d · yyyy"), locale))
}

internal fun formatChatDay(at: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val locale = AppLanguage.locale()
    val date = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    val thisYear = LocalDate.now(zone).year == date.year
    val pattern = when {
        locale.language == "zh" && thisYear -> "M月d日 EEE"
        locale.language == "zh" -> "yyyy年M月d日 EEE"
        thisYear -> "EEE, MMM d"
        else -> "EEE, MMM d, yyyy"
    }
    return date.format(formatter(pattern, locale))
}

internal fun sameLocalDay(first: Long, second: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean =
    Instant.ofEpochMilli(first).atZone(zone).toLocalDate() ==
        Instant.ofEpochMilli(second).atZone(zone).toLocalDate()

internal fun weekdayLabels(locale: Locale = AppLanguage.locale()): Map<DayOfWeek, String> {
    val narrow = DayOfWeek.entries.associateWith { it.getDisplayName(TextStyle.NARROW, locale) }
    val style = if (narrow.values.distinct().size == 7) TextStyle.NARROW else TextStyle.SHORT
    return DayOfWeek.entries.associateWith { it.getDisplayName(style, locale) }
}
