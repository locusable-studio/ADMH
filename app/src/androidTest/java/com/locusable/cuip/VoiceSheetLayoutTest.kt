package com.locusable.cuip

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.locusable.cuip.speech.VoiceState
import com.locusable.cuip.ui.theme.CuipTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class VoiceSheetLayoutTest {
    @get:Rule val compose = createComposeRule()
    @Test fun emptyRetryAndContinueStayCompactAndResetTranscript() {
        var state by mutableStateOf<VoiceState>(VoiceState.Empty("靠近麦克风，再说一次吧。"))
        var draft by mutableStateOf("")
        compose.setContent {
            CuipTheme {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    Surface(Modifier.testTag("capture")) {
                        VoiceCaptureContent(state, draft, 0f, onStop = { state = VoiceState.Transcribing },
                            onStart = { draft = ""; state = VoiceState.Recording(0) }, onSettings = {})
                    }
                }
            }
        }
        compose.onNodeWithText("重新录音").assertIsDisplayed()
        val emptyHeight = compose.onNodeWithTag("capture").fetchSemanticsNode().boundsInRoot.height
        compose.onNodeWithText("重新录音").performClick()
        compose.onNodeWithContentDescription("结束录音，剩余15秒").assertIsDisplayed()
        val recordingHeight = compose.onNodeWithTag("capture").fetchSemanticsNode().boundsInRoot.height
        assertTrue("Empty state must wrap its shorter content", emptyHeight < recordingHeight)
        compose.runOnIdle { state = VoiceState.Result("很长的已保存内容。".repeat(80)) }
        compose.onNodeWithText("继续录音").assertIsDisplayed().performClick()
        compose.onNodeWithText("说出你的想法…").assertIsDisplayed()
        compose.onNodeWithContentDescription("结束录音，剩余15秒").assertIsDisplayed().performClick()
        compose.onNodeWithText("正在转写").assertIsDisplayed()
        compose.runOnIdle { state = VoiceState.Failed("无法打开麦克风") }
        compose.onNodeWithText("无法打开麦克风").assertIsDisplayed()
        compose.onNodeWithText("重新录音").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("结束录音，剩余15秒").assertIsDisplayed()
    }
}
