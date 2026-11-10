package com.locusable.cuip

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.ui.assistant.IntakeConversationContent
import com.locusable.cuip.ui.assistant.VoiceCaptureContent
import com.locusable.cuip.ui.assistant.VoiceState
import com.locusable.cuip.ui.assistant.clarificationQuestion
import com.locusable.cuip.ui.cards.recordContainerColor
import com.locusable.cuip.ui.theme.*
import java.io.File
import org.junit.Rule
import org.junit.Test

class IntakeConversationUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun questionsStayInConversationWithoutContinueOrConfirmationButtons() {
        var dark by mutableStateOf(false)
        var state by mutableStateOf("needs_confirmation")
        compose.setContent {
            MaterialTheme(colorScheme = if (dark) CuipDarkColors else CuipLightColors, typography = Typography) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.width(320.dp).height(600.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp), color = recordContainerColor("note")) {
                            Text("护照放在书房抽屉", Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                        }
                        Spacer(Modifier.weight(1f))
                        IntakeConversationContent(CardRecord("1-a", File("unused"), "那天提醒我还钱", 0, aiState = state),
                            clarificationQuestion("time"))
                        VoiceCaptureContent(if (state == "needs_confirmation") VoiceState.Recording(1000) else VoiceState.Result(""),
                            if (state == "pending") "已进入对话的转写" else "", .3f, {}, {},
                            processing = state == "pending", conversationVisible = true)
                    }
                    }
                }
            }
        }
        repeat(2) { theme ->
            compose.onNodeWithText(appText(R.string.conversation_question_time)).assertIsDisplayed()
            compose.onNodeWithText(appText(R.string.conversation_listening)).assertIsDisplayed()
            compose.onNodeWithText("确认").assertDoesNotExist()
            compose.onNodeWithText("继续").assertDoesNotExist()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            File(context.externalCacheDir, "conversation-$theme.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            compose.runOnIdle { dark = true }
        }
        compose.runOnIdle { state = "pending" }
        compose.onNodeWithText(appText(R.string.conversation_processing)).assertIsDisplayed()
        compose.onNodeWithText("已进入对话的转写").assertDoesNotExist()
        compose.onNodeWithContentDescription(appText(R.string.stop_recording)).assertDoesNotExist()
    }
}
