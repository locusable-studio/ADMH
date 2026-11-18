package com.locusable.admh.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.settings.HIDE_SHORT_MEMORIES
import com.locusable.admh.data.settings.memoryDisplayPreferences
import com.locusable.admh.data.settings.rememberHideShortMemories

@Composable
internal fun FeatureSettings(onVocabulary: () -> Unit) {
    val context = LocalContext.current
    val hideShort = rememberHideShortMemories()
    val speakerRecognition = rememberSpeakerRecognitionEnabled()
    SettingsGroup {
        SettingsRow(appText(R.string.custom_vocabulary), onClick = onVocabulary)
        OptionSwitch(appText(R.string.speaker_recognition), "", speakerRecognition) {
            com.locusable.admh.data.settings.SpeakerRecognitionPreferences.setEnabled(context, it)
        }
        OptionSwitch(appText(R.string.memory_short_filter), appText(R.string.memory_short_filter_hint), hideShort) {
            memoryDisplayPreferences(context).edit().putBoolean(HIDE_SHORT_MEMORIES, it).apply()
        }
    }
}
