package com.locusable.cuip.ui.cards

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import com.locusable.cuip.AppLanguage
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay

internal fun formatReminderTime(at: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault(), locale: Locale = AppLanguage.locale()): String {
    val due = Instant.ofEpochMilli(at).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val chinese = locale.language == "zh"
   if (!chinese) {
       val day = when (due.toLocalDate()) {
           today -> "Today"
           today.plusDays(1) -> "Tomorrow"
           else -> due.format(DateTimeFormatter.ofPattern(if (due.year == today.year) "MMM d" else "MMM d, yyyy", Locale.ENGLISH))
       }
       return "$day ${due.format(DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH))}"
   }
   val day = when (due.toLocalDate()) {
        today -> "今日"
        today.plusDays(1) -> "明日"
        else -> due.format(DateTimeFormatter.ofPattern(if (due.year == today.year) "M月d日" else "yyyy年M月d日", Locale.CHINA))
    }
    return "$day ${due.format(DateTimeFormatter.ofPattern("H时mm分", Locale.CHINA))}"
}

@Composable
internal fun reminderTimeLabel(at: Long): String {
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(60_000 - value % 60_000)
        }
    }
    return formatReminderTime(at, now)
}
