package com.locusable.cuip

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.ui.AppContent
import com.locusable.cuip.ui.theme.CuipTheme
import java.io.File
import org.junit.Rule
import org.junit.Test

class RecordExpansionTest {
    @get:Rule val compose = createComposeRule()
    @Test fun reminderContentRemainsVisibleDuringPlayback() {
        var played = false
        compose.setContent {
            CuipTheme {
                AppContent(true, listOf(CardRecord("test", File("unused"), "明天下午三点提醒我取快递。",
                    System.currentTimeMillis(), 3000, category = "todo", reminderText = "取快递", reminderState = "needs_time")),
                    null, 0, false, { played = true }, {}, {}, targetRecordId = "test")
            }
        }
        compose.onNodeWithText("取快递", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("播放语音").performClick()
        org.junit.Assert.assertTrue(played)
        compose.onNodeWithText("取快递", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("更多操作").assertDoesNotExist()
        compose.onNodeWithText("设置提醒").assertDoesNotExist()
        compose.onNodeWithContentDescription(appText(R.string.archive)).assertIsDisplayed()
    }
}
