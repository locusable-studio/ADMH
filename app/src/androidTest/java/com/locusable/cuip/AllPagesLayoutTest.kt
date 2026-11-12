package com.locusable.cuip

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.domain.card.ItemLocation
import com.locusable.cuip.domain.card.LedgerEntry
import com.locusable.cuip.domain.card.MeasurementEntry
import com.locusable.cuip.speech.*
import com.locusable.cuip.ui.AppContent
import com.locusable.cuip.ui.assistant.CapsuleColorFilter
import com.locusable.cuip.ui.assistant.CapsuleToolbar
import com.locusable.cuip.ui.assistant.VoiceCaptureContent
import com.locusable.cuip.ui.assistant.VoiceState
import com.locusable.cuip.ui.cards.RecordCardContent
import com.locusable.cuip.ui.cards.recordContainerColor
import com.locusable.cuip.ui.cards.recordForegroundColor
import com.locusable.cuip.ui.theme.*
import java.io.File
import org.junit.Rule
import org.junit.Test

class AllPagesLayoutTest {
    @get:Rule val compose = createComposeRule()
    private fun tap(text: String) = compose.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick()
    private fun back() {
        compose.waitUntil(5000) { compose.onAllNodesWithContentDescription("返回").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("返回").performClick()
    }
    private fun assertModelActionReachable() {
        val action = if (compose.onAllNodesWithText("下载模型").fetchSemanticsNodes().isNotEmpty()) "下载模型" else "移除"
        compose.onNodeWithText(action).performScrollTo().assertIsDisplayed()
    }
    private fun snapshot(name: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.waitForIdle()
        if (name.endsWith("dialog") || name.endsWith("language")) android.os.SystemClock.sleep(350)
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot().let { bitmap ->
            File(context.externalCacheDir, "audit-$name.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

    @Test fun everySettingsBranchAndDialogOnSmallScreenInBothThemes() {
        var dark by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                MaterialTheme(colorScheme = if (dark) CuipDarkColors else CuipLightColors, typography = Typography) {
                    Box(Modifier.width(320.dp).height(600.dp)) {
                        AppContent(false, emptyList(), {}, {}, notificationsAllowed = false, exactAllowed = false)
                    }
                }
            }
        }
        repeat(2) {
            tap("外观")
            snapshot("$it-appearance")
            compose.onNodeWithText("跟随系统").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("深色").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("动态配色").performScrollTo().assertIsDisplayed()
            back()
            tap("语音输入")
            compose.onNodeWithText("预热语音模型").performScrollTo().assertIsDisplayed()
            tap("语音模型")
            compose.onNodeWithText("SenseVoice Small").assertIsDisplayed()
            assertModelActionReachable()
            snapshot("$it-speech-model")
            back(); back()
            tap("模型设置")
            for (model in listOf("通用模型", "决策模型")) {
                tap(model)
                compose.onNodeWithText("服务地址").performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("API 密钥").performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("验证连接").performScrollTo().assertIsDisplayed()
                snapshot("$it-$model")
                back()
            }
            tap("向量模型")
            compose.onNodeWithText("MiniLM").assertIsDisplayed()
            assertModelActionReachable()
            back(); back()
            tap("记录")
            compose.onNodeWithText("导出全部记录").assertIsDisplayed()
            tap("归档记录")
            compose.onNodeWithText("暂无归档记录").assertIsDisplayed()
            snapshot("$it-archive")
            compose.onNodeWithContentDescription("搜索归档记录").performTextInput("无匹配")
            android.os.SystemClock.sleep(350)
            compose.onNodeWithText("没有找到记录").performScrollTo().assertIsDisplayed()
            snapshot("$it-search-keyboard")
            compose.onNodeWithContentDescription("搜索归档记录").performImeAction()
            back(); back()
            compose.onNodeWithContentDescription("权限").performClick()
            for (label in listOf("麦克风", "提醒通知", "准时提醒", "默认数字助理"))
                compose.onNodeWithText(label).performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("关于").performClick()
            compose.onNodeWithText("版本").performScrollTo().assertIsDisplayed()
            snapshot("$it-about")
            tap(appText(R.string.language))
            compose.onNodeWithText("English").assertIsDisplayed()
            snapshot("$it-language")
            compose.onNodeWithText(appText(R.string.cancel)).performClick()
            compose.onNodeWithContentDescription("设置").performClick()
            compose.runOnIdle { dark = true }
        }
    }

    @Test fun everyRecordTypeAndVoiceStateRemainReachable() {
        val records = listOf(
            CardRecord("note", File("unused"), "笔记正文", 0),
            CardRecord("todo", File("unused"), "提醒原文", 0, category = "todo", reminderText = "提醒内容", reminderState = "needs_time"),
            CardRecord("item", File("unused"), "物品原文", 0, category = "item", items = listOf(ItemLocation("物品名称", "存放位置"))),
            CardRecord("ledger", File("unused"), "账本原文", 0, category = "ledger", ledgerEntry = LedgerEntry("12345678.90", "income", people = listOf("关联人"), items = listOf("关联物品"))),
            CardRecord("measurement", File("unused"), "今天体重65.5公斤", 0, category = "measurement", measurementEntry = MeasurementEntry("体重", "65.5", "公斤")),
            CardRecord("pending", File("unused"), "待处理原文", 0, category = "pending", aiState = "pending"),
            CardRecord("failed", File("unused"), "失败原文", 0, aiState = "error", aiError = "分析失败")
        )
        var dark by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                MaterialTheme(colorScheme = if (dark) CuipDarkColors else CuipLightColors) {
                    Column(Modifier.width(320.dp).height(600.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        records.forEach { record -> Surface(color = recordContainerColor(record.category, record.colorIndex), contentColor = recordForegroundColor(record.category, record.colorIndex)) {
                            RecordCardContent(record, {}, showColors = true)
                        } }
                        CapsuleToolbar(listOf(CapsuleColorFilter(1), CapsuleColorFilter(3)), null, true, false, true, {}, {}, {})
                        VoiceCaptureContent(VoiceState.Transcribing, "语音转写文字", 0f, {}, {})
                        VoiceCaptureContent(VoiceState.Failed("麦克风权限未开启，请在应用设置中开启。"), "", 0f, {}, {})
                    }
                }
            }
        }
        repeat(2) {
            for (text in listOf("笔记正文", "提醒内容", "物品名称", "+¥12345678.90", "关联人", "关联物品", "65.5 公斤", "待处理原文", "失败原文", "正在转写", appText(R.string.microphone_denied))) {
                compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
                snapshot("$it-record-$text")
            }
            compose.onNodeWithText("分析失败").assertDoesNotExist()
            compose.onNodeWithContentDescription("全部颜色").performScrollTo().assertIsDisplayed()
            compose.runOnIdle { dark = true }
        }
    }
}
