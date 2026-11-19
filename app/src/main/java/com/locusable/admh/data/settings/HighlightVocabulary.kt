package com.locusable.admh.data.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import org.json.JSONObject

internal object HighlightVocabulary {
    private const val KEY = "highlight-terms"

    private fun load(preferences: SharedPreferences): Map<String, String> {
        val terms = JSONObject(preferences.getString(KEY, "{}").orEmpty())
        return terms.keys().asSequence().associateWith { terms.getString(it) }
    }

    fun load(context: Context): Map<String, String> = load(memoryDisplayPreferences(context))

    @Synchronized
    fun save(context: Context, terms: Map<String, String>): Boolean =
        memoryDisplayPreferences(context).edit().putString(KEY, JSONObject(terms).toString()).commit()

    @Composable
    fun rememberTerms(): Map<String, String> {
        val context = LocalContext.current
        val preferences = remember(context) { memoryDisplayPreferences(context) }
        var terms by remember(preferences) { mutableStateOf(load(preferences)) }
        DisposableEffect(preferences) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == KEY || key == null) terms = load(preferences)
            }
            preferences.registerOnSharedPreferenceChangeListener(listener)
            terms = load(preferences)
            onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
        }
        return terms
    }
}
