package com.locusable.admh.data.settings

import android.content.Context

internal object SpeakerRecognitionPreferences {
    const val KEY = "enabled-since"
    fun preferences(context: Context) = com.locusable.admh.data.settings.StoragePreferences.get(context, "speaker-recognition")
    fun enabledSince(context: Context): Long = preferences(context).getLong(KEY, -1L)
    fun setEnabled(context: Context, enabled: Boolean) {
        if ((enabledSince(context) >= 0) == enabled) return
        preferences(context).edit().putLong(KEY, if (enabled) System.currentTimeMillis() else -1L).apply()
    }
}
