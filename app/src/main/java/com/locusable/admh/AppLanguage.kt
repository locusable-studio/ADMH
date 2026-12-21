package com.locusable.admh

import com.locusable.admh.prompts.AppPrompts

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
        if (Build.VERSION.SDK_INT < 33 && com.locusable.admh.data.AppStorage.available()) {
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
        (application as? AdmhApplication)?.refreshLocalizedWidgets()
    }

    fun locale(): Locale {
        if (!::application.isInitialized) return Locale.CHINESE
        val selected = selection()
        return if (selected.isEmpty()) Resources.getSystem().configuration.locales[0]
        else Locale.forLanguageTag(selected.substringBefore(','))
    }

    fun generationInstructions(locale: Locale = locale()): String {
        val language = if (locale.language == "zh") "zh" else "en"
        return AppPrompts.Common.language(language)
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
