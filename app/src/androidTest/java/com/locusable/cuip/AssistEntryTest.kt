package com.locusable.cuip

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class AssistEntryTest {
    @get:Rule val compose = createAndroidComposeRule<AssistActivity>()
    @Test fun systemEntryCompletionAllowsAssistantContentToAppear() {
        compose.waitUntil(timeoutMillis = 5000) {
            compose.onAllNodesWithText("语音模型").fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodesWithContentDescription("录音胶囊").fetchSemanticsNodes().isNotEmpty()
        }
        if (compose.onAllNodesWithText("语音模型").fetchSemanticsNodes().isNotEmpty()) {
            compose.onNodeWithText("语音模型").assertIsDisplayed()
        } else compose.onNodeWithContentDescription("录音胶囊").assertIsDisplayed()
    }
}
