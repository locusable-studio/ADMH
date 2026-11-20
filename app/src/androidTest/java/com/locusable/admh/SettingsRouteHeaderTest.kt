package com.locusable.admh

import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.locusable.admh.ui.AppContent
import com.locusable.admh.ui.settings.settingLabel
import com.locusable.admh.ui.settings.SettingsDestination
import com.locusable.admh.ui.settings.AiSetupScreen
import com.locusable.admh.ui.theme.AdmhTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class SettingsRouteHeaderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun heading(title: String) = compose.onNode(hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

    @Test fun allSettingsRoutesExposeTheSharedHeading() {
        compose.setContent { AdmhTheme { AppContent(true, emptyList(), {}, {}, initialSettings = true) } }
        capture("settings-overview.png")
        val appearance = compose.onNodeWithText(appText(R.string.appearance)).getUnclippedBoundsInRoot()
        val features = compose.onNodeWithText(appText(R.string.feature_settings)).getUnclippedBoundsInRoot()
        assertTrue(appearance.top < features.top)
        SettingsDestination.entries.filter { it.parent == null }.forEach { destination ->
            compose.onNodeWithText(appText(destination.summary)).performScrollTo().assertIsDisplayed()
        }
        capture("settings-overview-bottom.png")
        val routes = listOf(
            listOf("外观"), listOf("功能设置"), listOf("声纹设置"), listOf("声纹设置", "声纹"),
            listOf("词汇"), listOf("词汇", "自定义词汇"), listOf("词汇", "高亮词汇"),
            listOf("长期记忆"),
            listOf("模型设置"), listOf("模型设置", "通用模型"),
            listOf("模型设置", "语音模型"), listOf("模型设置", "声纹模型"), listOf("模型设置", "向量模型"))
        for (route in routes) {
            route.forEach { compose.onNodeWithText(settingLabel(it)).performScrollTo().performClick() }
            heading(settingLabel(route.last())).assertIsDisplayed()
            if (route.last() == "功能设置") {
                capture("feature-settings.png")
                val items = listOf(
                    R.string.show_audio_tags, R.string.memory_short_filter,
                    R.string.delete_original_audio, R.string.chat_haptics, R.string.automatic_reminders,
                ).map { compose.onNodeWithText(appText(it)) }
                val rowPositions = items.map { it.getUnclippedBoundsInRoot().top }
                assertEquals(rowPositions.sorted(), rowPositions)
                items.forEach { item ->
                    item.performScrollTo().assertIsDisplayed()
                }
                val reminders = items.last()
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
            }
            if (route.last() == "声纹设置") {
                compose.onNodeWithText(appText(R.string.speaker_recognition)).assertIsDisplayed()
                capture("voiceprint-settings.png")
            }
            if (route.last() == "词汇") capture("vocabulary-settings.png")
            if (route.last() == "通用模型") capture("ai-input-reference.png")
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

    private fun capture(name: String, dialog: Boolean = false) {
        val node = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
        node.captureToImage().asAndroidBitmap().let { bitmap ->
            File(compose.activity.cacheDir, name).outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }
}
