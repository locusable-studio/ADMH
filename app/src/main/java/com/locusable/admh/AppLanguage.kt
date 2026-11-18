package com.locusable.admh

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.util.Locale

internal object AppLanguage {
    private lateinit var application: Application
    private var cachedConfiguration: Configuration? = null
    private var cachedContext: Context? = null

    fun initialize(app: Application) {
        application = app
        if (!com.locusable.admh.data.AppStorage.available()) return
        if (Build.VERSION.SDK_INT < 33) {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(
                com.locusable.admh.data.settings.StoragePreferences.get(app, "language").getString("tags", "") ?: ""))
        }

    }

    fun selection(): String = if (Build.VERSION.SDK_INT >= 33) {
        application.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags()
    } else AppCompatDelegate.getApplicationLocales().toLanguageTags()

    fun select(tags: String) {
        if (Build.VERSION.SDK_INT < 33) {
            com.locusable.admh.data.settings.StoragePreferences.get(application, "language").edit().putString("tags", tags).apply()
        }
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tags))
    }

    fun locale(): Locale {
        if (!::application.isInitialized) return Locale.CHINESE
        val selected = selection()
        return if (selected.isEmpty()) Resources.getSystem().configuration.locales[0]
        else Locale.forLanguageTag(selected.substringBefore(','))
    }

    fun generationInstructions(locale: Locale = locale()): String {
        val language = if (locale.language == "zh") "zh" else "en"
        return """
            Output language: $language (the current app language).
            Write all newly generated titles, summaries, narrative text, highlight descriptions, card descriptions, answers and questions in this language.
            This language requirement takes precedence over the language of source material, previous drafts, stored summaries and examples in skills. Rewrite prior generated prose into the current app language when producing an updated result.
            Translate time-of-day expressions into the output language; for English use early morning, morning, noon, afternoon and evening.
            Preserve verbatim quotations, evidence spans, user-authored note content, proper names, IDs, enum values and structured machine fields. Do not translate or rewrite raw transcripts or source evidence.
        """.trimIndent()
    }

    @Synchronized
    fun context(): Context {
        val configuration = Configuration(application.resources.configuration)
        val tags = selection()
        configuration.setLocales(if (tags.isEmpty()) Resources.getSystem().configuration.locales
            else android.os.LocaleList.forLanguageTags(tags))
        if (cachedConfiguration != configuration) {
            cachedContext = application.createConfigurationContext(configuration)
            cachedConfiguration = configuration
        }
        return checkNotNull(cachedContext)
    }
}

internal fun appText(@StringRes resource: Int, vararg args: Any): String =
    AppLanguage.context().getString(resource, *args)
