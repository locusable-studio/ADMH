package com.locusable.cuip

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.ui.assistant.ConversationBubbles
import com.locusable.cuip.ui.assistant.ConversationMessage
import com.locusable.cuip.ui.theme.CuipTheme
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ConversationBubblesTest {
    @get:Rule val compose = createComposeRule()

    @Test fun latestPairWrapsAndTapExpandsHistory() {
        compose.setContent {
            CuipTheme {
                Box(Modifier.width(360.dp).height(640.dp)) {
                    ConversationBubbles(listOf(
                        ConversationMessage("明天提醒我取快递", true),
                        ConversationMessage("明天几点？", false),
                        ConversationMessage("直接保存为笔记", true),
                        ConversationMessage("已保存：明天取快递", false)
                    ), Modifier.testTag("bubbles"), 320.dp, "session")
                }
            }
        }
        compose.onNodeWithText("明天提醒我取快递").assertDoesNotExist()
        compose.onNodeWithText("直接保存为笔记").assertIsDisplayed()
        compose.onNodeWithText("已保存：明天取快递").assertIsDisplayed()
        val compact = compose.onNodeWithTag("bubbles").fetchSemanticsNode().boundsInRoot.height
        assertTrue(compact < 320 * InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density)
        screenshot("conversation-compact.png")
        compose.onNodeWithTag("bubbles").performClick()
        compose.onNodeWithTag("bubbles").assertHeightIsEqualTo(320.dp)
        compose.onNodeWithText("明天提醒我取快递", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        screenshot("conversation-expanded.png")
        compose.onNodeWithTag("bubbles").performClick()
        compose.onNodeWithText("明天提醒我取快递").assertDoesNotExist()
        assertEquals(compact, compose.onNodeWithTag("bubbles").fetchSemanticsNode().boundsInRoot.height, 0.5f)
    }

    @Test fun expansionSurvivesTurnReplacementAndNewConversationIsAlwaysReachable() {
        val expansion = mutableStateOf(false)
        val session = mutableStateOf("first")
        var resets = 0
        compose.setContent {
            CuipTheme {
                ConversationBubbles(listOf(ConversationMessage("语音 " + session.value, true),
                    ConversationMessage("回复", false)), Modifier.testTag("bubbles"), 320.dp,
                    session.value, expansion) { resets++ }
            }
        }
        compose.onNodeWithContentDescription(appText(R.string.new_conversation)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, resets); assertFalse(expansion.value) }
        compose.onNodeWithTag("bubbles").performClick()
        compose.runOnIdle { session.value = "second" }
        compose.onNodeWithTag("bubbles").assertHeightIsEqualTo(320.dp)
        compose.onNodeWithContentDescription(appText(R.string.new_conversation)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(2, resets); assertTrue(expansion.value) }
    }

@Test fun tenTurnHintFitsBesideNewChatInBothThemes() {
    var dark by mutableStateOf(false)
    compose.setContent {
        androidx.compose.material3.MaterialTheme(colorScheme = if (dark) com.locusable.cuip.ui.theme.CuipDarkColors else com.locusable.cuip.ui.theme.CuipLightColors) {
            Box(Modifier.width(320.dp).height(640.dp)) {
                ConversationBubbles((1..10).flatMap { listOf(ConversationMessage("第${it}轮语音", true), ConversationMessage("已处理第${it}轮", false)) },
                    Modifier.testTag("bubbles"), 320.dp, onNewConversation = {})
            }
        }
    }
    for (night in listOf(false, true)) {
        compose.runOnIdle { dark = night }
        compose.onNodeWithText(appText(R.string.conversation_turn_limit, 10, 10)).assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.new_conversation)).assertIsDisplayed()
        screenshot(if (night) "conversation-limit-dark.png" else "conversation-limit-light.png")
    }
    compose.onNodeWithTag("bubbles").performClick()
    compose.onNodeWithTag("bubbles").assertHeightIsEqualTo(320.dp)
    compose.onNodeWithText(appText(R.string.conversation_turn_limit, 10, 10)).assertIsDisplayed()
}

    private fun screenshot(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        val file = File(instrumentation.targetContext.externalCacheDir, name)
        file.outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("cp ${file.absolutePath} /data/local/tmp/$name")).use { it.readBytes() }
    }
}
