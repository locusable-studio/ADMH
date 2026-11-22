package com.locusable.admh

import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.locusable.admh.ui.AppContent
import com.locusable.admh.ui.components.HighlightColor
import com.locusable.admh.ui.settings.settingLabel
import com.locusable.admh.ui.settings.SettingsDestination
import com.locusable.admh.ui.settings.AiSetupScreen
import com.locusable.admh.ui.settings.DangerZone
import com.locusable.admh.ui.settings.TokenUsagePage
import androidx.compose.foundation.layout.PaddingValues
import com.locusable.admh.data.TokenUsageStore
import com.locusable.admh.data.settings.FullAccessPreferences
import com.locusable.admh.ui.theme.AdmhTheme
import com.locusable.admh.ui.theme.ThemeMode
import com.locusable.admh.ui.theme.ThemePreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject

class SettingsRouteHeaderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun heading(title: String) = compose.onNode(hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

    @Test fun tappingTokenUsageDateDoesNotReachHome() {
        var homeTaps = 0
        compose.setContent {
            AdmhTheme {
                AppContent(true, emptyList(), {}, {}, initialSettings = true,
                    home = { _, _, _, _ -> Box(Modifier.fillMaxSize().clickable { homeTaps++ }) })
            }
        }
        val title = appText(R.string.token_usage)
        compose.onNodeWithText(title).performScrollTo().performClick()
        val date = java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
            .withLocale(AppLanguage.locale()).format(LocalDate.now())
        compose.onNodeWithText(date).performTouchInput { click() }
        heading(title).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, homeTaps) }
    }

    @Test fun tokenUsageImportsOlderRecordsAndFiltersByPeriod() {
        val root = kotlin.io.path.createTempDirectory(compose.activity.cacheDir.toPath(), "token-usage-").toFile()
        val context = object : ContextWrapper(compose.activity) {
            override fun getFilesDir() = root
            override fun getNoBackupFilesDir() = root
        }
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
        fun usage(at: Long, purpose: String, input: Int, output: Int) = JSONObject().put("at", at)
            .put("purpose", purpose).put("inputTokens", input).put("outputTokens", output).put("cachedInputTokens", 200)
        try {
            File(root, "response-usage.previous.jsonl").writeText(
                usage(today - 1, "background:summarize_day", 1_000_000, 0).toString() + "\n")
            TokenUsageStore.record(context, usage(today, "conversation_tool_step", 1_200, 300), diagnostics = null)
            TokenUsageStore.record(context, usage(today, "background:partition_topics", 2_000, 0), diagnostics = null)
            compose.setContent {
                AdmhTheme {
                    CompositionLocalProvider(LocalContext provides context) { TokenUsagePage(PaddingValues()) }
                }
            }
            compose.waitUntil(5_000) { compose.onAllNodesWithText("3.5K").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(appText(R.string.token_usage_conversation)).assertIsDisplayed()
            compose.onNodeWithText("1.5K").assertIsDisplayed()
            compose.onNodeWithText(appText(R.string.token_usage_requests, 2)).assertIsDisplayed()
            compose.onNodeWithContentDescription(appText(R.string.token_usage_previous)).performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText("1M").fetchSemanticsNodes().size == 2 }
            compose.onNodeWithText(appText(R.string.token_usage_all)).performClick()
            val allRequests = appText(R.string.token_usage_requests, 3)
            compose.waitUntil(5_000) { compose.onAllNodesWithText(allRequests).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(allRequests).assertIsDisplayed()
            val totals = kotlinx.coroutines.runBlocking { TokenUsageStore.totals(context, null, zone).values }
            assertEquals(1_003_500L, totals.sumOf { it.total })
            assertEquals(3, totals.sumOf { it.requests })
            val db = com.locusable.admh.data.RecordingDatabase.get(context).readableDatabase
            assertEquals("admh.db", File(db.path).name)
            db.rawQuery("SELECT count(*) FROM token_usage", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(3, it.getInt(0))
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun fullAccessRequiresConfirmationToEnable() {
        val root = kotlin.io.path.createTempDirectory(compose.activity.cacheDir.toPath(), "full-access-").toFile()
        val context = object : ContextWrapper(compose.activity) {
            override fun getFilesDir() = root
        }
        try {
            compose.setContent {
                AdmhTheme {
                    CompositionLocalProvider(LocalContext provides context) { DangerZone() }
                }
            }
            val toggle = compose.onNodeWithText(appText(R.string.full_access))
            toggle.assertIsOff().performClick()
            heading(appText(R.string.full_access_confirm_title)).assertIsDisplayed()
            assertEquals(false, FullAccessPreferences.enabled(context))
            compose.onNodeWithText(appText(R.string.cancel)).performClick()
            toggle.assertIsOff().performClick()
            compose.onNodeWithText(appText(R.string.full_access_confirm_action)).performClick()
            toggle.assertIsOn()
            assertEquals(true, FullAccessPreferences.enabled(context))
            toggle.performClick().assertIsOff()
            assertEquals(false, FullAccessPreferences.enabled(context))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun allSettingsRoutesExposeTheSharedHeading() {
        compose.setContent { AdmhTheme { AppContent(true, emptyList(), {}, {}, initialSettings = true) } }
        capture("settings-overview.png")
        val appearance = compose.onNodeWithText(appText(R.string.appearance)).getUnclippedBoundsInRoot()
        val preferences = heading(appText(R.string.settings_usage_preferences))
        assertTrue(appearance.top < preferences.getUnclippedBoundsInRoot().top)
        compose.onNodeWithText(appText(R.string.long_term_memory)).assertDoesNotExist()
        SettingsDestination.entries.filter { it.parent == null }.forEach { destination ->
            compose.onNodeWithText(appText(destination.summary)).performScrollTo().assertIsDisplayed()
        }
        preferences.performScrollTo().assertIsDisplayed()
        val items = listOf(
            R.string.show_audio_tags, R.string.memory_short_filter, R.string.chat_haptics,
            R.string.automatic_reminders,
        ).map { compose.onNodeWithText(appText(it)) }
        val rowPositions = items.map { it.getUnclippedBoundsInRoot().top }
        assertEquals(rowPositions.sorted(), rowPositions)
        items.forEach { it.performScrollTo().assertIsDisplayed() }
        items[1].performScrollTo().assertIsOn().assertIsNotEnabled()
        capture("settings-overview-bottom.png")
        val reminders = items[3].performScrollTo()
        val wasOn = reminders.fetchSemanticsNode().config[SemanticsProperties.ToggleableState] ==
            androidx.compose.ui.state.ToggleableState.On
        if (!wasOn) reminders.performClick()
        try {
            reminders.assertIsOn()
            compose.onNodeWithText(appText(R.string.notification_permission)).assertDoesNotExist()
            compose.onNodeWithText(appText(R.string.exact_permission)).assertDoesNotExist()
        } finally {
            if (!wasOn) reminders.performClick()
        }
        val routes = listOf(
            listOf("外观"), listOf("声纹设置"), listOf("声纹设置", "声纹"),
            listOf("词汇"), listOf("词汇", "自定义词汇"), listOf("词汇", "高亮词汇"),
            listOf("模型设置"), listOf("模型设置", "通用模型"),
            listOf("模型设置", "语音模型"), listOf("模型设置", "声纹模型"), listOf("模型设置", "向量模型"))
        for (route in routes) {
            route.forEach { compose.onNodeWithText(settingLabel(it)).performScrollTo().performClick() }
            heading(settingLabel(route.last())).assertIsDisplayed()
            if (route.last() == "声纹设置") {
                compose.onNodeWithText(appText(R.string.speaker_recognition)).assertIsDisplayed()
                capture("voiceprint-settings.png")
            }
            if (route.last() == "词汇") capture("vocabulary-settings.png")
            if (route.last() == "通用模型") {
                assertModelFormWithProvider()
                capture("ai-input-reference.png")
            }
            for (parent in route.dropLast(1).asReversed().map(::settingLabel) + appText(R.string.settings)) {
                compose.onNodeWithContentDescription(appText(R.string.back)).performClick()
                heading(parent).assertIsDisplayed()
            }
        }
        for (page in listOf("权限", "关于")) {
            compose.onNodeWithText(settingLabel(page)).performScrollTo().performClick()
            heading(settingLabel(page)).assertIsDisplayed()
            if (page == "权限") {
                compose.onNodeWithText(appText(R.string.notification_permission)).performScrollTo().assertIsDisplayed()
                if (android.os.Build.VERSION.SDK_INT >= 31) {
                    compose.onNodeWithText(appText(R.string.exact_permission)).performScrollTo().assertIsDisplayed()
                }
            }
            compose.onNodeWithContentDescription(appText(R.string.back)).performClick()
        }
    }

    @Test fun setupUsesSharedSemanticHeading() {
        compose.setContent { AdmhTheme { AiSetupScreen(onFinish = {}) } }
        heading(appText(R.string.speech_model)).assertIsDisplayed()
    }

    @Test fun setupGeneralModelShowsTheFormWithProvider() {
        compose.setContent { AdmhTheme { AiSetupScreen(initialStep = 3, onFinish = {}) } }
        heading(appText(R.string.general_model)).assertIsDisplayed()
        assertModelFormWithProvider()
    }

    private fun assertModelFormWithProvider() {
        for (field in listOf(R.string.ai_provider, R.string.model_name, R.string.api_key)) {
            compose.onNodeWithText(appText(field)).performScrollTo().assertIsDisplayed()
        }
    }

    @Test fun aboutLanguageDialogKeepsSelectionAndCanDismiss() {
        compose.setContent { AdmhTheme { AppContent(true, emptyList(), {}, {}, initialSettings = true) } }
        compose.onNodeWithText(settingLabel("关于")).performScrollTo().performClick()
        heading(appText(R.string.about)).assertIsDisplayed()
        compose.onNodeWithText(appText(R.string.app_name)).assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithText(appText(R.string.version)).assertIsDisplayed().assertHasNoClickAction()
        capture("about-reference.png")
        compose.onNodeWithText(appText(R.string.language)).performScrollTo().performClick()
        heading(appText(R.string.language)).assertIsDisplayed()
        compose.onNode(hasText("English") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNode(hasText("简体中文") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNode(hasText(appText(R.string.system_language)) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        capture("language-reference.png", dialog = true)
        compose.onNodeWithText(appText(R.string.cancel)).performClick()
        compose.onNodeWithText(appText(R.string.cancel)).assertDoesNotExist()
        heading(appText(R.string.about)).assertIsDisplayed()
    }

    @Test fun vocabularyEditorsShareADialogAndKeepEveryHighlightColorReachable() {
        compose.setContent { AdmhTheme { AppContent(true, emptyList(), {}, {}, initialSettings = true) } }
        compose.onNodeWithText(appText(R.string.vocabulary_settings)).performClick()
        for (page in listOf(SettingsDestination.CUSTOM_VOCABULARY, SettingsDestination.HIGHLIGHT_VOCABULARY)) {
            compose.onNodeWithText(appText(page.title)).performClick()
            compose.onNodeWithText(appText(R.string.custom_vocabulary_add)).performClick()
            heading(appText(R.string.custom_vocabulary_add)).assertIsDisplayed()
            capture("vocabulary-${page.name}.png", dialog = true)
            if (page == SettingsDestination.HIGHLIGHT_VOCABULARY) {
                for (color in HighlightColor.entries) {
                    compose.onNodeWithContentDescription(appText(color.label)).performScrollTo().assertIsDisplayed()
                }
                compose.onNodeWithContentDescription(appText(HighlightColor.PURPLE.label)).performClick().assertIsSelected()
            }
            compose.onNodeWithText(appText(R.string.cancel)).performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.onNodeWithContentDescription(appText(R.string.back)).performClick()
        }
    }

    @Test fun appearanceShowsCurrentThemeAndUpdatesItFromThePicker() {
        val original = ThemePreference.modeState(compose.activity).value
        val next = if (original == ThemeMode.DARK) ThemeMode.LIGHT else ThemeMode.DARK
        fun label(mode: ThemeMode) = if (mode == ThemeMode.SYSTEM) appText(R.string.system_theme) else settingLabel(mode.label)
        fun option(mode: ThemeMode) = compose.onNode(hasText(label(mode)) and hasAnyAncestor(isDialog()))
        compose.setContent { AdmhTheme { AppContent(true, emptyList(), {}, {}, initialSettings = true) } }
        try {
            compose.onNodeWithText(appText(R.string.appearance)).performClick()
            capture("appearance-reference.png")
            val row = compose.onNode(hasText(appText(R.string.theme_mode)) and hasClickAction())
            row.assertTextContains(label(original)).performClick()
            heading(appText(R.string.theme_mode)).assertIsDisplayed()
            option(original).assertIsSelected()
            capture("theme-picker.png", dialog = true)
            option(next).performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            row.assertTextContains(label(next))
            row.performClick()
            option(next).assertIsSelected()
            compose.onNodeWithText(appText(R.string.cancel)).performClick()
            row.assertTextContains(label(next))
        } finally {
            compose.runOnIdle { ThemePreference.setMode(compose.activity, original) }
        }
    }

    private fun capture(name: String, dialog: Boolean = false) {
        val node = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
        node.captureToImage().asAndroidBitmap().let { bitmap ->
            File(compose.activity.cacheDir, name).outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }
}
