package com.locusable.admh.data.settings

import android.content.Context

internal object JournalPermissions {
    private fun prefs(context: Context) = context.getSharedPreferences("journal-actions",Context.MODE_PRIVATE)
    fun destructive(context: Context) = prefs(context).getBoolean("destructive",false)
    fun automatic(context: Context) = prefs(context).getBoolean("auto-notes",false)
    fun allowDestructive(context: Context, value: Boolean) = prefs(context).edit().putBoolean("destructive",value).apply()
    fun allowAutomatic(context: Context, value: Boolean) = prefs(context).edit().putBoolean("auto-notes",value).apply()
}
