package com.locusable.admh.ui.settings

import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.locusable.admh.data.settings.SpeakerRecognitionPreferences

@Composable
internal fun rememberSpeakerRecognitionEnabled(): Boolean {
    val context = LocalContext.current
    val preferences = remember(context) { SpeakerRecognitionPreferences.preferences(context) }
    var enabled by remember(preferences) { mutableStateOf(SpeakerRecognitionPreferences.enabledSince(context) >= 0) }
    DisposableEffect(preferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            enabled = SpeakerRecognitionPreferences.enabledSince(context) >= 0
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        enabled = SpeakerRecognitionPreferences.enabledSince(context) >= 0
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return enabled
}
