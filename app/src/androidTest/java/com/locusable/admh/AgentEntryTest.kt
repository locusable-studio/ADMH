package com.locusable.admh

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Rule
import org.junit.Test

class AgentEntryTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Test fun applicationOpensTextAgentAndKeepsDraftWhenBrowsingCardsAndMemories() {
        compose.onNodeWithTag("agent-home").assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.start_recording)).assertDoesNotExist()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(compose.activity.externalCacheDir, "agent-main-current.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        compose.onNodeWithTag("chat-input").performTextInput("今天聊了哪些安排？")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(appText(R.string.note_cards)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(appText(R.string.note_cards)).performClick()
        compose.onNodeWithTag("note-library").assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.back)).assertTextContains(appText(R.string.home))
        compose.onNodeWithContentDescription(appText(R.string.back)).performClick()
        compose.onNodeWithTag("chat-input").assertTextContains("今天聊了哪些安排？")
        compose.onNodeWithText(appText(R.string.all_day_memory)).performClick()
        compose.onNodeWithText(appText(R.string.memory_raw_hint)).assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.back)).assertTextContains(appText(R.string.home))
        compose.onNodeWithContentDescription(appText(R.string.back)).performClick()
        compose.onNodeWithTag("chat-input").assertTextContains("今天聊了哪些安排？")
    }
}
