package com.locusable.cuip

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.locusable.cuip.speech.SavedRecording
import com.locusable.cuip.ui.theme.CuipTheme
import org.junit.Rule
import org.junit.Test
import java.io.File

class LibraryLayoutTest {
    @get:Rule val compose = createComposeRule()
    @Test fun opensSettingsAndArchiveReturnsToSettings() {
        compose.setContent {
            CuipTheme {
                LibraryScreen(true, listOf(
                    SavedRecording("active", File("unused"), "未归档内容", 1),
                    SavedRecording("archived", File("unused"), "归档内容", 2, archived = true)
                ), null, 0, false, {}, {}, {})
            }
        }
        compose.onNodeWithText("Cuip Assistant").assertIsDisplayed()
        compose.onNodeWithContentDescription("搜索归档记录").assertDoesNotExist()
        compose.onNodeWithText("未归档内容").assertDoesNotExist()
        compose.onNodeWithText("归档记录").performScrollTo().performClick()
        compose.onNodeWithText("归档内容").assertIsDisplayed()
        compose.onNodeWithText("未归档内容").assertDoesNotExist()
        compose.onNodeWithContentDescription("播放语音").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithContentDescription("默认色").assertDoesNotExist()
        compose.onNodeWithText("归档内容").assertHasNoClickAction()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("Cuip Assistant").assertIsDisplayed()
        compose.onNodeWithContentDescription("搜索归档记录").assertDoesNotExist()
    }

    @Test fun reminderTargetOpensArchivedRecord() {
        compose.setContent {
            CuipTheme {
                LibraryScreen(true, listOf(SavedRecording("reminder", File("unused"), "提醒内容", 1, archived = true)),
                    null, 0, false, {}, {}, {}, targetRecordId = "reminder")
            }
        }
        compose.onNodeWithText("提醒内容").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("Cuip Assistant").assertIsDisplayed()
    }
}
