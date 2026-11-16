package com.locusable.cuip

import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.locusable.cuip.ui.AppContent
import com.locusable.cuip.ui.settings.settingLabel
import com.locusable.cuip.ui.settings.AiSetupScreen
import com.locusable.cuip.ui.theme.CuipTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File

class SettingsRouteHeaderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun heading(title: String) = compose.onNode(hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

    @Test fun archiveUsesSameHeaderAsRecordsAndSearchRemainsUsable() {
        compose.setContent {
            CuipTheme {
                AppContent(true, emptyList(), {}, {}, initialSettings = true)
            }
        }
        compose.onNodeWithText(settingLabel("记录")).performClick()
        val records = heading(settingLabel("记录")).fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText(appText(R.string.archive_records)).performClick()
        val archive = heading(appText(R.string.archive_records)).fetchSemanticsNode().boundsInRoot
        assertEquals(records.top, archive.top, 0.5f)
        assertEquals(records.height, archive.height, 0.5f)
        compose.onNodeWithContentDescription(appText(R.string.search_archive)).performTextInput("不存在")
        compose.onNodeWithText(appText(R.string.no_results)).assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.clear_search)).performClick()
        compose.onNodeWithText(appText(R.string.empty_archive)).assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.search_archive)).performImeAction()
        compose.waitForIdle()
        compose.onRoot().captureToImage().asAndroidBitmap().let { bitmap ->
            File(compose.activity.cacheDir, "archive-header.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

    @Test fun allSettingsRoutesExposeTheSharedHeading() {
        compose.setContent { CuipTheme { AppContent(true, emptyList(), {}, {}, initialSettings = true) } }
        val routes = listOf(
            listOf("外观"), listOf("语音输入"), listOf("语音输入", "语音模型"),
            listOf("模型设置"), listOf("模型设置", "通用模型"),
            listOf("模型设置", "向量模型"), listOf("记录"))
        for (route in routes) {
            route.forEach { compose.onNodeWithText(settingLabel(it)).performClick() }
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

    @Test fun notificationDetailsKeepHeadingVisibleAfterTargetScroll() {
        val record = com.locusable.cuip.domain.card.CardRecord(
            "header-record", File(compose.activity.cacheDir, "header-record.wav"), "测试记录正文", System.currentTimeMillis())
        compose.setContent {
            CuipTheme {
                AppContent(true, listOf(record), {}, {}, targetRecordId = record.id)
            }
        }
        heading(appText(R.string.record_details)).assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.search_archive)).assertDoesNotExist()
        compose.onNodeWithText("测试记录正文").assertIsDisplayed()
    }

    @Test fun setupUsesSharedSemanticHeading() {
        compose.setContent { CuipTheme { AiSetupScreen(onFinish = {}) } }
        heading(appText(R.string.models)).assertIsDisplayed()
    }

    @Test fun aboutLanguageDialogKeepsSelectionAndCanDismiss() {
        compose.setContent { CuipTheme { AppContent(true, emptyList(), {}, {}, initialSettings = true) } }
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
