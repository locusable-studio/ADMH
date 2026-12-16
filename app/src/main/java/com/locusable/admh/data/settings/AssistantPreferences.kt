package com.locusable.admh.data.settings

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class AssistantOptions(
    val resumeRecording: Boolean = true,
    val retainAudio: Boolean = false,
    val warmSpeech: Boolean = false,
    val warmSpeaker: Boolean = false,
    val warmEmbedding: Boolean = false
)

internal object AssistantPreferences {
    private val changes = MutableStateFlow(0L)
    val revisions = changes.asStateFlow()
    fun load(context: Context): AssistantOptions {
        val prefs = com.locusable.admh.data.settings.StoragePreferences.get(context, "assistant-options")
        return AssistantOptions(prefs.getBoolean("resume-recording", true), prefs.getBoolean("retain-audio", false), prefs.getBoolean("warm-speech", false), prefs.getBoolean("warm-speaker", false), prefs.getBoolean("warm-embedding", false))
    }
    fun save(context: Context, options: AssistantOptions) {
        com.locusable.admh.data.settings.StoragePreferences.get(context, "assistant-options").edit()
            .putBoolean("resume-recording", options.resumeRecording)
            .putBoolean("retain-audio", options.retainAudio).putBoolean("warm-speech", options.warmSpeech)
            .putBoolean("warm-speaker", options.warmSpeaker)
            .putBoolean("warm-embedding", options.warmEmbedding).apply()
        changes.value += 1
    }
}
