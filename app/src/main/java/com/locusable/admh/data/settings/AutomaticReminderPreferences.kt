package com.locusable.admh.data.settings

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import android.content.SharedPreferences

internal object AutomaticReminderPreferences {
    private const val KEY = "automatic-reminders"
    private fun preferences(context: Context) = StoragePreferences.get(context, "assistant-options")
    fun enabled(context: Context) = preferences(context).getBoolean(KEY, false)
    fun setEnabled(context: Context, enabled: Boolean) = preferences(context).edit().putBoolean(KEY, enabled).apply()

    @Composable
    fun rememberEnabled(): Boolean {
        val context = LocalContext.current
        val preferences = remember(context) { preferences(context) }
        var enabled by remember(preferences) { mutableStateOf(enabled(context)) }
        DisposableEffect(preferences) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == KEY || key == null) enabled = enabled(context)
            }
            preferences.registerOnSharedPreferenceChangeListener(listener)
            enabled = enabled(context)
            onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
        }
        return enabled
    }
}
