package com.locusable.cuip

import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom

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
import com.locusable.cuip.speech.*
import com.locusable.cuip.ui.theme.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class AllPagesLayoutTest {
    @get:Rule val compose = createComposeRule()
    private fun tap(text: String) = compose.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick()
    private fun back() = compose.onNodeWithContentDescription("返回").performClick()

    @Test fun everySettingsBranchAndDialogOnSmallScreenInBothThemes() {
        var dark by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                MaterialTheme(colorScheme = if (dark) CuipDarkColors else CuipLightColors, typography = Typography) {
                    Box(Modifier.width(320.dp).height(600.dp)) {
                        LibraryScreen(false, emptyList(), null, 0, false, {}, {}, {}, notificationsAllowed = false, exactAllowed = false)
                    }
                }
            }
        }
        repeat(2) {
            tap("外观")
            compose.onNodeWithText("跟随系统").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("深色").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("动态配色").performScrollTo().assertIsDisplayed()
            back()
            tap("语音输入")
            compose.onNodeWithText("预热语音模型").performScrollTo().assertIsDisplayed()
            tap("语音模型")
            compose.onNodeWithText("SenseVoice Small").assertIsDisplayed()
            compose.onNodeWithText("下载模型").performScrollTo().assertIsDisplayed()
            back(); back()
            tap("模型设置")
            for (model in listOf("通用模型", "决策模型")) {
                tap(model)
                compose.onNodeWithText("服务地址").performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("API 密钥").performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("验证连接").performScrollTo().assertIsDisplayed()
                back()
            }
            tap("向量模型")
            compose.onNodeWithText("MiniLM").assertIsDisplayed()
            compose.onNodeWithText("下载模型").performScrollTo().assertIsDisplayed()
            back(); back()
            tap("待办提醒")
            tap("未指定日期时")
            compose.onNodeWithText("默认日期").assertIsDisplayed()
            compose.onNodeWithText("取消").performClick()
            tap("未指定时刻时")
            onView(isAssignableFrom(android.widget.TimePicker::class.java)).check(matches(isDisplayed()))
            onView(withId(android.R.id.button1)).check(matches(isDisplayed()))
            onView(withId(android.R.id.button2)).perform(click())
            back()
            tap("记录")
            compose.onNodeWithText("导出全部记录").assertIsDisplayed()
            tap("归档记录")
            compose.onNodeWithText("暂无归档记录").assertIsDisplayed()
            compose.onNodeWithContentDescription("搜索归档记录").performTextInput("无匹配")
            compose.onNodeWithText("没有找到记录").performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("搜索归档记录").performImeAction()
            back(); back()
            compose.onNodeWithContentDescription("权限").performClick()
            for (label in listOf("麦克风", "提醒通知", "准时提醒", "默认数字助理"))
                compose.onNodeWithText(label).performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("关于").performClick()
            compose.onNodeWithText("版本").performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("设置").performClick()
            compose.runOnIdle { dark = true }
        }
    }

    @Test fun everyRecordTypeAndVoiceStateRemainReachable() {
        val records = listOf(
            SavedRecording("note", File("unused"), "笔记正文", 0),
            SavedRecording("todo", File("unused"), "提醒原文", 0, category = "todo", reminderText = "提醒内容", reminderState = "needs_time"),
            SavedRecording("item", File("unused"), "物品原文", 0, category = "item", items = listOf(ItemLocation("物品名称", "存放位置"))),
            SavedRecording("ledger", File("unused"), "账本原文", 0, category = "ledger", ledgerEntry = LedgerEntry("12345678.90", "income", people = listOf("关联人"), items = listOf("关联物品"))),
            SavedRecording("pending", File("unused"), "待处理原文", 0, category = "pending", aiState = "pending"),
            SavedRecording("failed", File("unused"), "失败原文", 0, aiState = "error", aiError = "分析失败")
        )
        var dark by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                MaterialTheme(colorScheme = if (dark) CuipDarkColors else CuipLightColors) {
                    Column(Modifier.width(320.dp).height(600.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        records.forEach { record -> Surface(color = recordContainerColor(record.category, record.colorIndex)) {
                            RecordCardContent(record, null, 0, false, {}, {}, showColors = true)
                        } }
                        CapsuleToolbar(listOf(CapsuleColorFilter(1), CapsuleColorFilter(3)), null, true, false, true, {}, {}, {}, {})
                        VoiceCaptureContent(VoiceState.Transcribing, "语音转写文字", 0f, {}, {}, {})
                        VoiceCaptureContent(VoiceState.Failed("权限未开启"), "", 0f, {}, {}, {})
                    }
                }
            }
        }
        repeat(2) {
            for (text in listOf("笔记正文", "提醒内容", "物品名称", "+¥12345678.90", "关联人", "关联物品", "待处理原文", "分析失败", "正在转写", "打开应用设置")) {
                compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
            }
            compose.onNodeWithContentDescription("全部颜色").performScrollTo().assertIsDisplayed()
            compose.runOnIdle { dark = true }
        }
    }
}
