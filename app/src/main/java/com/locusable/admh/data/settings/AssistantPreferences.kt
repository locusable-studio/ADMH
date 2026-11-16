package com.locusable.admh.data.settings

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class AssistantOptions(
    val autoRecord: Boolean = true,
    val warmSpeech: Boolean = false
)

internal object AssistantPreferences {
    private val changes = MutableStateFlow(0L)
    val revisions = changes.asStateFlow()
    fun load(context: Context): AssistantOptions {
        val prefs = context.getSharedPreferences("assistant-options", Context.MODE_PRIVATE)
        return AssistantOptions(prefs.getBoolean("auto-record", true), prefs.getBoolean("warm-speech", false))
    }
    fun save(context: Context, options: AssistantOptions) {
        context.getSharedPreferences("assistant-options", Context.MODE_PRIVATE).edit()
            .putBoolean("auto-record", options.autoRecord).putBoolean("warm-speech", options.warmSpeech)
            .remove("reminder-day").remove("reminder-minute").apply()
        changes.value += 1
    }
}
