package com.locusable.admh.data.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext

internal const val HIDE_SHORT_MEMORIES = "hide-single-character"
internal const val SHOW_AUDIO_TAGS = "show-audio-tags"

internal fun memoryDisplayPreferences(context: Context): SharedPreferences =
    com.locusable.admh.data.settings.StoragePreferences.get(context, "memory-display")

@Composable
internal fun rememberHideShortMemories(): Boolean = rememberMemoryDisplayFlag(HIDE_SHORT_MEMORIES, false)

@Composable
internal fun rememberShowAudioTags(): Boolean = rememberMemoryDisplayFlag(SHOW_AUDIO_TAGS, true)

@Composable
private fun rememberMemoryDisplayFlag(flag: String, default: Boolean): Boolean {
    val context = LocalContext.current
    val preferences = remember(context) { memoryDisplayPreferences(context) }
    var enabled by remember(preferences, flag, default) { mutableStateOf(preferences.getBoolean(flag, default)) }
    DisposableEffect(preferences, flag, default) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == flag || key == null) enabled = preferences.getBoolean(flag, default)
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        enabled = preferences.getBoolean(flag, default)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return enabled
}
