package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.Column

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.settings.ChatHapticsPreferences
import com.locusable.admh.data.settings.JournalPermissions
import com.locusable.admh.data.settings.SHOW_AUDIO_TAGS
import com.locusable.admh.data.settings.memoryDisplayPreferences
import com.locusable.admh.data.settings.rememberShowAudioTags

@Composable
private fun AudioTagSetting() {
    val context = LocalContext.current
    val showAudioTags = rememberShowAudioTags()
    OptionSwitch(appText(R.string.show_audio_tags),appText(R.string.show_audio_tags_hint),showAudioTags) {
        memoryDisplayPreferences(context).edit().putBoolean(SHOW_AUDIO_TAGS,it).apply()
    }
}

@Composable
internal fun UsagePreferences() {
    val context = LocalContext.current
    var automatic by remember(context) { mutableStateOf(JournalPermissions.automatic(context)) }
    var chatHaptics by remember(context) { mutableStateOf(ChatHapticsPreferences.enabled(context)) }
    Column {
        com.locusable.admh.ui.components.Caption(appText(R.string.settings_usage_preferences))
        SettingsGroup {
            AudioTagSetting()
            OptionSwitch(appText(R.string.j_auto), appText(R.string.j_auto_info), automatic) {
                JournalPermissions.allowAutomatic(context, it)
                automatic = it
            }
            OptionSwitch(appText(R.string.chat_haptics), appText(R.string.chat_haptics_hint), chatHaptics) {
                ChatHapticsPreferences.setEnabled(context, it)
                chatHaptics = it
            }
        }
    }
}
