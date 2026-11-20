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
import org.junit.Rule
import org.junit.Test
import java.io.File

class SettingsRouteHeaderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun heading(title: String) = compose.onNode(hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

    @Test fun allSettingsRoutesExposeTheSharedHeading() {
        compose.setContent { AdmhTheme { AppContent(true, emptyList(), {}, {}, initialSettings = true) } }
        capture("settings-overview.png")
        SettingsDestination.entries.filter { it.parent == null }.forEach { destination ->
            compose.onNodeWithText(appText(destination.summary)).performScrollTo().assertIsDisplayed()
        }
        capture("settings-overview-bottom.png")
        val routes = listOf(
            listOf("外观"), listOf("记忆显示"), listOf("录音与识别"), listOf("录音与识别", "声纹"),
            listOf("词汇", "自定义词汇"), listOf("词汇", "高亮词汇"),
            listOf("助手与提醒"), listOf("助手与提醒", "长期记忆"),
            listOf("模型设置"), listOf("模型设置", "通用模型"),
            listOf("模型设置", "语音模型"), listOf("模型设置", "声纹模型"), listOf("模型设置", "向量模型"))
        for (route in routes) {
            route.forEach { compose.onNodeWithText(settingLabel(it)).performScrollTo().performClick() }
            heading(settingLabel(route.last())).assertIsDisplayed()
            if (route.last() == "通用模型") capture("ai-input-reference.png")
            repeat(route.size) { compose.onNodeWithContentDescription(appText(R.string.back)).performClick() }
            heading(appText(R.string.settings)).assertIsDisplayed()
        }
        for (page in listOf("权限", "关于")) {
            compose.onNodeWithText(settingLabel(page)).performScrollTo().performClick()
            heading(if (page == "关于") appText(R.string.app_name) else settingLabel(page)).assertIsDisplayed()
            compose.onNodeWithContentDescription(appText(R.string.back)).performClick()
        }
    }

    @Test fun setupUsesSharedSemanticHeading() {
        compose.setContent { AdmhTheme { AiSetupScreen(onFinish = {}) } }
        heading(appText(R.string.models)).assertIsDisplayed()
    }

    @Test fun aboutLanguageDialogKeepsSelectionAndCanDismiss() {
        compose.setContent { AdmhTheme { AppContent(true, emptyList(), {}, {}, initialSettings = true) } }
        compose.onNodeWithText(settingLabel("关于")).performScrollTo().performClick()
        heading(appText(R.string.app_name)).assertIsDisplayed()
        capture("about-reference.png")
        compose.onNodeWithText(appText(R.string.language)).performScrollTo().performClick()
        compose.onNode(hasText("English") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNode(hasText("简体中文") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNode(hasText(appText(R.string.system_language)) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        capture("language-reference.png", dialog = true)
        compose.onNodeWithText(appText(R.string.cancel)).performClick()
        compose.onNodeWithText(appText(R.string.cancel)).assertDoesNotExist()
        heading(appText(R.string.app_name)).assertIsDisplayed()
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
