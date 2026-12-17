package com.locusable.admh.data.settings

import android.content.Context

internal object JournalPermissions {
    private const val AUTO_APPLY = "auto_apply_dangerous"
    private fun prefs(context: Context) = context.getSharedPreferences("journal-actions",Context.MODE_PRIVATE)
    fun autoApplyDangerous(context: Context) = prefs(context).getBoolean(AUTO_APPLY, false)
    fun setAutoApplyDangerous(context: Context, value: Boolean) =
        prefs(context).edit().remove("destructive").putBoolean(AUTO_APPLY, value).apply()
}
