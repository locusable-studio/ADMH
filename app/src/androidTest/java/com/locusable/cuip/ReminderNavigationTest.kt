package com.locusable.cuip

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.locusable.cuip.speech.SavedRecording
import com.locusable.cuip.ui.theme.CuipTheme
import org.junit.Rule
import org.junit.Test
import java.io.File

class ReminderNavigationTest {
    @get:Rule val compose = createComposeRule()
    @Test fun notificationTargetScrollsToOlderRecord() {
        val records = (0..30).map { SavedRecording("$it", File("unused"), "记录 $it", System.currentTimeMillis() - it * 1000L) }
        compose.setContent {
            CuipTheme { LibraryScreen(true, records, null, 0, false, {}, {}, {}, {}, targetRecordId = "30") }
        }
        compose.onNodeWithText("记录 30").assertIsDisplayed()
    }
}
