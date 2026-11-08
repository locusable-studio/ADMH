package com.locusable.cuip

import android.content.Context
import com.locusable.cuip.reminders.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class AssistantOptions(
    val autoRecord: Boolean = true,
    val warmSpeech: Boolean = false,
    val reminder: ReminderDefaults = ReminderDefaults()
)

internal object AssistantPreferences {
    private val changes = MutableStateFlow(0L)
    val revisions = changes.asStateFlow()
    fun load(context: Context): AssistantOptions {
        val prefs = context.getSharedPreferences("assistant-options", Context.MODE_PRIVATE)
        val day = runCatching { DefaultReminderDay.valueOf(prefs.getString("reminder-day", "NEXT")!!) }.getOrDefault(DefaultReminderDay.NEXT)
        return AssistantOptions(prefs.getBoolean("auto-record", true), prefs.getBoolean("warm-speech", false),
            ReminderDefaults(day, prefs.getInt("reminder-minute", 720).coerceIn(0, 1439)))
    }
    fun save(context: Context, options: AssistantOptions) {
        context.getSharedPreferences("assistant-options", Context.MODE_PRIVATE).edit()
            .putBoolean("auto-record", options.autoRecord).putBoolean("warm-speech", options.warmSpeech)
            .putString("reminder-day", options.reminder.day.name).putInt("reminder-minute", options.reminder.minuteOfDay).apply()
        changes.value += 1
    }
}
