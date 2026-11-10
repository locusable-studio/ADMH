package com.locusable.cuip

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.locusable.cuip.ui.assistant.VoiceCaptureContent
import com.locusable.cuip.ui.assistant.VoiceState
import com.locusable.cuip.ui.theme.CuipTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class VoiceSheetLayoutTest {
    @get:Rule val compose = createComposeRule()
    @Test fun capsuleSupportsSilentFinishContinueAndTranscriptionWithoutCountdownText() {
        var state by mutableStateOf<VoiceState>(VoiceState.Empty("未检测到语音"))
        var draft by mutableStateOf("")
        compose.setContent {
            CuipTheme {
                Surface(Modifier.width(280.dp).testTag("capture")) {
                    VoiceCaptureContent(state, draft, 0f, onStop = { state = VoiceState.Transcribing },
                        onStart = { draft = ""; state = VoiceState.Recording(0) })
                }
            }
        }
        val idleBounds = compose.onNodeWithContentDescription(appText(R.string.recording_capsule)).fetchSemanticsNode().boundsInRoot
        assertEquals(idleBounds.height, idleBounds.width, 1f)
        compose.onNodeWithContentDescription(appText(R.string.start_recording)).assertIsDisplayed().performClick()
        val activeBounds = compose.onNodeWithContentDescription(appText(R.string.recording_capsule)).fetchSemanticsNode().boundsInRoot
        assertTrue(activeBounds.width > idleBounds.width)
        assertEquals(idleBounds.height, activeBounds.height, 1f)
        assertEquals(idleBounds.right, activeBounds.right, 1f)
        compose.onNodeWithContentDescription(appText(R.string.stop_recording)).assertIsDisplayed()
        compose.onNodeWithText("30").assertDoesNotExist()
        compose.runOnIdle { draft = "正在识别的内容" }
        compose.onNodeWithText("正在识别的内容").assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.stop_recording)).performClick()
        compose.onNodeWithText(appText(R.string.transcribing)).assertIsDisplayed()
        compose.runOnIdle { state = VoiceState.Result("已保存内容"); draft = "旧转写" }
        compose.onNodeWithText("旧转写").assertDoesNotExist()
        compose.runOnIdle { state = VoiceState.Empty("未识别到有效内容，本次未保存。") }
        compose.onNodeWithText(appText(R.string.recording_no_speech)).assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithContentDescription(appText(R.string.start_recording)).assertIsDisplayed().performClick()
        compose.onNodeWithText("旧转写").assertDoesNotExist()
        compose.runOnIdle { state = VoiceState.Failed("麦克风权限未开启，请在应用设置中开启。") }
        compose.onNodeWithText(appText(R.string.microphone_denied)).assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithText("打开应用设置").assertDoesNotExist()
    }
    @Test fun longTranscriptFollowsLatestText() {
        var draft by mutableStateOf("开始")
        compose.setContent {
            CuipTheme {
                Box(Modifier.width(280.dp)) {
                    VoiceCaptureContent(VoiceState.Recording(1000), draft, 0f, {}, {})
                }
            }
        }
        compose.runOnIdle { draft = "这是一段连续转写的文本。".repeat(100) }
        val range = compose.onNodeWithText(draft, useUnmergedTree = true).fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange]
        assertTrue(range.maxValue() > 0f)
        assertEquals(range.maxValue(), range.value(), 1f)
    }

    @Test fun microphoneRemainsAtRightEdgeDuringCollapse() {
        var state by mutableStateOf<VoiceState>(VoiceState.Recording(1000))
        compose.setContent {
            CuipTheme {
                Box(Modifier.width(280.dp)) {
                    VoiceCaptureContent(state, "", 0f, {}, {})
                }
            }
        }
        val right = compose.onNodeWithContentDescription(appText(R.string.stop_recording)).fetchSemanticsNode().boundsInRoot.right
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { state = VoiceState.Empty("无内容") }
        compose.mainClock.advanceTimeBy(96)
        val during = compose.onNodeWithContentDescription(appText(R.string.start_recording)).fetchSemanticsNode().boundsInRoot.right
        assertEquals(right, during, 1f)
        compose.mainClock.autoAdvance = true
    }

    @Test fun waveformTapDoesNotDismissButOutsideTapDoes() {
        var state by mutableStateOf<VoiceState>(VoiceState.Recording(1000))
        var dismissed = false
        var stopped = false
        compose.setContent {
            CuipTheme {
                Box(Modifier.width(280.dp).clickable { dismissed = true }) {
                    VoiceCaptureContent(state, "", 0f, { stopped = true }, {})
                }
            }
        }
        compose.onNodeWithContentDescription(appText(R.string.recording_capsule)).performTouchInput {
            click(Offset(width * 0.2f, center.y))
        }
        assertFalse(dismissed)
        assertFalse(stopped)
        compose.runOnIdle { state = VoiceState.Transcribing }
        compose.onNodeWithContentDescription(appText(R.string.recording_capsule)).performTouchInput {
            click(Offset(width * 0.2f, center.y))
        }
        assertFalse(dismissed)
        compose.onRoot().performTouchInput { click(Offset(2f, 20f)) }
        assertTrue(dismissed)
    }

}
