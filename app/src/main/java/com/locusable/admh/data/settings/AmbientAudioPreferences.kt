package com.locusable.admh.data.settings

import android.content.Context

internal object AmbientAudioPreferences {
    private const val KEY = "delete-after-transcription"
    private fun preferences(context: Context) = StoragePreferences.get(context, "ambient-capture")

    fun deleteAfterTranscription(context: Context): Boolean = preferences(context).getBoolean(KEY, false)

    fun setDeleteAfterTranscription(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(KEY, enabled).apply()
    }
}
