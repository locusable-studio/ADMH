package com.locusable.admh.data.settings

import android.content.Context

internal object AgentExecutionPreferences {
    private const val DANGEROUS = "allow-dangerous-operations"
    private const val AUTOMATIC = "automatic-execution"
    private fun preferences(context: Context) = StoragePreferences.get(context, "assistant-options")

    fun allowsDangerousOperations(context: Context): Boolean = preferences(context).let {
        it.getBoolean(DANGEROUS, it.getBoolean("full-access", false))
    }

    fun isAutomatic(context: Context): Boolean = preferences(context).getBoolean(AUTOMATIC, false)

    fun setDangerousOperations(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(DANGEROUS, enabled).remove("full-access").apply()
    }

    fun setAutomatic(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(AUTOMATIC, enabled).apply()
    }
}
