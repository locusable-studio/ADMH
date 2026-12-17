package com.locusable.admh.ui.settings

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.settings.ChatHapticsPreferences
import com.locusable.admh.data.settings.FILTER_LOW_INFORMATION
import com.locusable.admh.data.settings.SHOW_AUDIO_TAGS
import com.locusable.admh.data.settings.memoryDisplayPreferences
import com.locusable.admh.data.settings.rememberFilterLowInformation
import com.locusable.admh.data.settings.rememberShowAudioTags

@Composable
internal fun LowInformationFilterSetting() {
    val context = LocalContext.current
    val filtering = rememberFilterLowInformation()
    OptionSwitch(appText(R.string.filter_low_information), appText(R.string.filter_low_information_hint), filtering) {
        memoryDisplayPreferences(context).edit().putBoolean(FILTER_LOW_INFORMATION, it).apply()
    }
}

@Composable
internal fun AudioTagSetting() {
    val context = LocalContext.current
    val showAudioTags = rememberShowAudioTags()
    OptionSwitch(appText(R.string.show_audio_tags), appText(R.string.show_audio_tags_hint), showAudioTags) {
        memoryDisplayPreferences(context).edit().putBoolean(SHOW_AUDIO_TAGS, it).apply()
    }
}

@Composable
internal fun ChatHapticsSetting() {
    val context = LocalContext.current
    var chatHaptics by remember(context) { mutableStateOf(ChatHapticsPreferences.enabled(context)) }
    OptionSwitch(appText(R.string.chat_haptics), appText(R.string.chat_haptics_hint), chatHaptics) {
        ChatHapticsPreferences.setEnabled(context, it)
        chatHaptics = it
    }
}
