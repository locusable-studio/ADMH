package com.locusable.cuip

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.domain.card.LedgerEntry
import com.locusable.cuip.ui.AppContent
import com.locusable.cuip.ui.theme.CuipTheme
import com.locusable.cuip.ui.theme.ThemePreference
import java.io.File
import org.junit.Rule
import org.junit.Test

class LibraryLayoutTest {
    @get:Rule val compose = createComposeRule()
    @Test fun opensSettingsAndArchiveReturnsToSettings() {
        compose.setContent {
            CuipTheme {
                AppContent(true, listOf(
                    CardRecord("active", File("unused"), "未归档内容", 1),
                    CardRecord("archived", File("unused"), "归档内容", 2, archived = true),
                    CardRecord("ledger", File("unused"), "午餐支出", 3, category = "ledger", archived = true,
                        ledgerEntry = LedgerEntry("35", "expense", items = listOf("咖啡")))
                ), null, 0, false, {}, {}, {})
            }
        }
        compose.onNodeWithText("Cuip Assistant").assertIsDisplayed()
        compose.onNodeWithContentDescription("搜索归档记录").assertDoesNotExist()
        compose.onNodeWithText("未归档内容").assertDoesNotExist()
        compose.onNodeWithText("记录").performClick()
        compose.onNodeWithText("归档记录").performScrollTo().performClick()
        compose.onNodeWithText("归档内容").assertIsDisplayed()
        compose.onNodeWithText("未归档内容").assertDoesNotExist()
        compose.onAllNodesWithContentDescription("播放语音")[0].assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithContentDescription("玫瑰").assertDoesNotExist()
        compose.onNodeWithText("归档内容").assertHasNoClickAction()
        compose.onNodeWithContentDescription("搜索归档记录").performTextInput("咖啡")
        compose.onNodeWithText("午餐支出").assertIsDisplayed()
        compose.onNodeWithText("归档内容").assertDoesNotExist()
        compose.onNodeWithContentDescription("搜索归档记录").performImeAction()
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("导出全部记录").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("Cuip Assistant").assertIsDisplayed()
        compose.onNodeWithContentDescription("搜索归档记录").assertDoesNotExist()
    }

    @Test fun reminderTargetOpensArchivedRecord() {
        compose.setContent {
            CuipTheme {
                AppContent(true, listOf(CardRecord("reminder", File("unused"), "提醒内容", 1, archived = true)),
                    null, 0, false, {}, {}, {}, targetRecordId = "reminder")
            }
        }
        compose.onNodeWithText("提醒内容").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("Cuip Assistant").assertIsDisplayed()
    }
    @Test fun deliveredNotificationKeepsActiveTargetVisibleAfterHandling() {
        val target = androidx.compose.runtime.mutableStateOf<String?>("active")
        compose.setContent {
            CuipTheme {
                AppContent(true, listOf(CardRecord("active", File("unused"), "提醒原文", 1,
                    category = "todo", reminderText = "买牛奶", reminderState = "delivered")),
                    null, 0, false, {}, {}, {}, targetRecordId = target.value, onTargetHandled = { target.value = null })
            }
        }
        compose.onNodeWithText("买牛奶").assertIsDisplayed()
        compose.onNodeWithContentDescription("搜索归档记录").assertDoesNotExist()
        compose.runOnIdle { org.junit.Assert.assertNull(target.value) }
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("导出全部记录").assertIsDisplayed()
    }

    @Test fun dynamicColorRowIsLabeledAndTogglesFromItsTitle() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val previous = ThemePreference.state(context).value
        try {
            ThemePreference.setDynamic(context, false)
            compose.setContent { CuipTheme { AppContent(true, emptyList(), null, 0, false, {}, {}, {}) } }
            compose.onNodeWithText("外观").performClick()
            compose.onNodeWithText("动态配色").assertIsOff().performClick().assertIsOn()
        } finally { ThemePreference.setDynamic(context, previous) }
    }
}
