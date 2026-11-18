package com.locusable.admh.data.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext

internal const val HIDE_SHORT_MEMORIES = "hide-single-character"

internal fun memoryDisplayPreferences(context: Context): SharedPreferences =
    context.getSharedPreferences("memory-display", Context.MODE_PRIVATE)

@Composable
internal fun rememberHideShortMemories(): Boolean {
    val context = LocalContext.current
    val preferences = remember(context) { memoryDisplayPreferences(context) }
    var enabled by remember(preferences) { mutableStateOf(preferences.getBoolean(HIDE_SHORT_MEMORIES, false)) }
    DisposableEffect(preferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == HIDE_SHORT_MEMORIES || key == null) enabled = preferences.getBoolean(HIDE_SHORT_MEMORIES, false)
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        enabled = preferences.getBoolean(HIDE_SHORT_MEMORIES, false)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return enabled
}
