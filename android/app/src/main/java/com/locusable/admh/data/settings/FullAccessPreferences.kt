package com.locusable.admh.data.settings

import android.content.Context

internal object FullAccessPreferences {
    private const val KEY = "full-access"
    private fun preferences(context: Context) = StoragePreferences.get(context, "assistant-options")

    fun enabled(context: Context): Boolean = preferences(context).getBoolean(KEY, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(KEY, enabled).apply()
    }
}
