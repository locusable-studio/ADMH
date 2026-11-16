package com.locusable.admh.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.capture.HIDE_SHORT_MEMORIES
import com.locusable.admh.capture.memoryDisplayPreferences
import com.locusable.admh.capture.rememberHideShortMemories

@Composable
internal fun FeatureSettings() {
    val context = LocalContext.current
    val hideShort = rememberHideShortMemories()
    SettingsGroup {
        OptionSwitch(appText(R.string.memory_short_filter), appText(R.string.memory_short_filter_hint), hideShort) {
            memoryDisplayPreferences(context).edit().putBoolean(HIDE_SHORT_MEMORIES, it).apply()
        }
    }
}
