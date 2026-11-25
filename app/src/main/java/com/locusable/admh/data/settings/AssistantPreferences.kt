package com.locusable.admh.data.settings

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class AssistantOptions(
    val autoRecord: Boolean = true,
    val warmSpeech: Boolean = false,
    val warmSpeaker: Boolean = false,
    val warmEmbedding: Boolean = false
)

internal object AssistantPreferences {
    private val changes = MutableStateFlow(0L)
    val revisions = changes.asStateFlow()
    fun load(context: Context): AssistantOptions {
        val prefs = com.locusable.admh.data.settings.StoragePreferences.get(context, "assistant-options")
        return AssistantOptions(prefs.getBoolean("auto-record", true), prefs.getBoolean("warm-speech", false), prefs.getBoolean("warm-speaker", false), prefs.getBoolean("warm-embedding", false))
    }
    fun save(context: Context, options: AssistantOptions) {
        com.locusable.admh.data.settings.StoragePreferences.get(context, "assistant-options").edit()
            .putBoolean("auto-record", options.autoRecord).putBoolean("warm-speech", options.warmSpeech)
            .putBoolean("warm-speaker", options.warmSpeaker)
            .putBoolean("warm-embedding", options.warmEmbedding)
            .remove("reminder-day").remove("reminder-minute").apply()
        changes.value += 1
    }
}
