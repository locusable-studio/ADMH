package com.locusable.admh.data.settings

import android.content.Context

internal object ChatHapticsPreferences {
    private const val KEY = "chat-haptics"

    fun enabled(context: Context): Boolean =
        StoragePreferences.get(context, "assistant-options").getBoolean(KEY, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        StoragePreferences.get(context, "assistant-options").edit().putBoolean(KEY, enabled).apply()
    }
}
