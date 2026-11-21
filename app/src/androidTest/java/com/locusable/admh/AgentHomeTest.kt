package com.locusable.admh

import android.app.Application
import android.content.ContextWrapper
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.locusable.admh.capture.AmbientRecorder
import com.locusable.admh.capture.CaptureState
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.ui.assistant.AgentHomeScreen
import com.locusable.admh.ui.assistant.ClarificationCard
import com.locusable.admh.domain.conversation.ClarificationPrompt
import com.locusable.admh.domain.conversation.ClarificationQuestion
import com.locusable.admh.domain.conversation.QuestionReply
import com.locusable.admh.ui.assistant.OperationApprovalPanel
import com.locusable.admh.domain.conversation.OperationApproval
import com.locusable.admh.ui.assistant.ConversationViewModel
import com.locusable.admh.ui.assistant.ConversationMessageText
import com.locusable.admh.ui.assistant.ConversationProcess
import com.locusable.admh.domain.conversation.ConversationToolStep
import com.locusable.admh.ui.settings.ConversationMemoryDialog
import com.locusable.admh.ui.theme.AdmhTheme
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*

class AgentHomeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun thinkingProcessTogglesSummaryAndInlineToolRowsTogether() {
        val step = ConversationToolStep("search_memory", "预算")
        val steps = mutableStateOf(listOf(step))
        val running = mutableStateOf(true)
        val expanded = mutableStateOf(false)
        compose.setContent {
            AdmhTheme {
                androidx.compose.runtime.key(running.value) {
                    ConversationProcess(steps.value, "摘要正文", running.value, expanded.value) {
                        expanded.value = !expanded.value
                    }
                }
            }
        }
        val header = compose.onNodeWithText(appText(R.string.chat_thinking_process))
        val summary = compose.onNodeWithText("摘要正文")
        val toolLabel = appText(R.string.chat_tool_search_memory)
        val inProgress = appText(R.string.chat_tool_in_progress)
        val pending = compose.onNodeWithText("$toolLabel · $inProgress")
        summary.assertDoesNotExist()
        pending.assertDoesNotExist()
        header.performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("摘要正文").fetchSemanticsNodes().isNotEmpty() }
        summary.assertIsDisplayed().assertHasNoClickAction()
        pending.assertIsDisplayed().assertHasNoClickAction()
        compose.runOnIdle {
            steps.value = listOf(step.copy(status = "completed", resultCount = 3))
        }
        compose.runOnIdle { running.value = false }
        summary.assertIsDisplayed()
        val result = appText(R.string.chat_tool_result_count, 3)
        val completed = compose.onNodeWithText("$toolLabel · $result")
        completed.assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithText("预算", substring = true).assertDoesNotExist()
        header.performClick()
        summary.assertDoesNotExist()
        completed.assertDoesNotExist()
    }

    @Test fun longTermMemoryDialogLoadsAndSavesEditableText() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val root = File(app.cacheDir, "memory-editor-${System.nanoTime()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
        try {
            assertTrue(ConversationMemory.replace(context, ConversationMemory.read(context).revision, "原来的长期偏好"))
            compose.setContent {
                CompositionLocalProvider(LocalContext provides context) {
                    AdmhTheme { ConversationMemoryDialog {} }
                }
            }
            val editor = compose.onNode(hasSetTextAction())
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasSetTextAction() and hasText("原来的长期偏好")).fetchSemanticsNodes().isNotEmpty()
            }
            editor.performTextReplacement("我手动修改的偏好")
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            compose.onNodeWithText(appText(R.string.save)).performClick()
            compose.waitUntil(5_000) { ConversationMemory.read(context).text == "我手动修改的偏好" }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun assistantRendersMarkdownBeforeTheStreamFinishes() {
        val reply = mutableStateOf("# 更新进度\n\n- **已完成**")
        compose.setContent {
            AdmhTheme { ConversationMessageText(reply.value, fromUser = false, streaming = true) }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("已完成").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("更新进度").assertIsDisplayed()
        compose.runOnIdle { reply.value += "\n\n```kotlin\nval first = 1\nval second = 2" }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("val second = 2", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("已完成").assertIsDisplayed()
        compose.onNodeWithText("val second = 2", substring = true).assertIsDisplayed()
    }

    @Test fun clarificationCardAdvancesSingleChoiceAndSubmitsMultipleAndSkippedTogether() {
        val prompt = ClarificationPrompt("questionnaire", emptyList(), listOf(
            ClarificationQuestion("选哪个项目？", "项目范围", listOf("甲", "乙")),
            ClarificationQuestion("选哪些资料？", options = listOf("方案", "预算"), multiple = true),
            ClarificationQuestion("需要标题吗？"),
        ))
        var submission: List<QuestionReply>? = null
        compose.setContent { AdmhTheme { ClarificationCard(prompt, enabled = true) { submission = it } } }
        compose.onNodeWithText("项目范围").assertIsDisplayed()
        compose.onNodeWithText("甲").performClick()
        compose.onNodeWithText("选哪些资料？").assertIsDisplayed()
        compose.onNodeWithText("方案").performClick()
        compose.onNodeWithText("预算").performClick()
        compose.onNodeWithTag("clarification-custom").performScrollTo().performTextInput("进度")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithText(appText(R.string.question_previous)).performClick()
        compose.onNodeWithText("甲").assertIsSelected().performClick()
        compose.onNodeWithTag("clarification-custom").assertTextContains("进度")
        compose.onNodeWithText(appText(R.string.question_next)).performClick()
        compose.onNodeWithText(appText(R.string.question_skip)).performClick()
        compose.runOnIdle {
            assertEquals(listOf(QuestionReply(listOf("甲")), QuestionReply(listOf("方案", "预算"), "进度"), QuestionReply(skipped = true)), submission)
        }
    }

    @Test fun approvalPanelShowsEachChangeAndOnlyAllowsActiveProposals() {
        val approval = mutableStateOf(OperationApproval("call", listOf("修改甲", "删除乙", "操作三", "操作四", "操作五", "操作六"), Long.MAX_VALUE))
        val decisions = mutableListOf<Boolean>()
        compose.setContent { AdmhTheme { OperationApprovalPanel(approval.value, enabled = true, decisions::add) } }
        compose.onNodeWithText("修改甲").assertIsDisplayed()
        compose.onNodeWithText("删除乙").assertIsDisplayed()
        compose.onNodeWithText("操作五").assertIsDisplayed()
        compose.onNodeWithText("操作六").assertDoesNotExist()
        compose.onNodeWithText(appText(R.string.approval_batch_total, 6)).assertIsDisplayed()
        compose.onNodeWithText(appText(R.string.approval_execute)).performClick()
        compose.runOnIdle { approval.value = approval.value.copy(expiresAt = 0L) }
        compose.onNodeWithText(appText(R.string.approval_execute)).assertIsNotEnabled()
        compose.onNodeWithText(appText(R.string.cancel)).performClick()
        compose.runOnIdle { assertEquals(listOf(true, false), decisions) }
    }

    @Test fun homeUsesTextAndSeparatesMemoriesFromCards() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val root = File(app.cacheDir, "agent-home-${System.nanoTime()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
        val voice = ConversationViewModel(app, context)
        var memoriesOpened = false
        var notesOpened = false
        val previous = AmbientRecorder.state.value
        try {
            AmbientRecorder.mutableState.value = CaptureState(recording = true)
            compose.setContent { AdmhTheme {
                AgentHomeScreen(voice, PaddingValues(16.dp), {}, { notesOpened = true }, { memoriesOpened = true }, {})
            } }
            val longTermMemory = compose.onNodeWithContentDescription(appText(R.string.long_term_memory))
            val settings = compose.onNodeWithContentDescription(appText(R.string.settings))
            assertTrue(longTermMemory.getUnclippedBoundsInRoot().left < settings.getUnclippedBoundsInRoot().left)
            longTermMemory.performClick()
            compose.onNode(isDialog()).assertIsDisplayed()
            compose.onNodeWithText(appText(R.string.cancel)).performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            longTermMemory.assertIsDisplayed()
            val bitmap = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            File(app.externalCacheDir, "agent-home-current.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            compose.onNodeWithTag("chat-input").assertIsDisplayed().performTextInput("今天聊了什么？")
            compose.onNodeWithTag("chat-send").assertIsEnabled()
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            compose.onNodeWithContentDescription(appText(R.string.start_recording)).assertDoesNotExist()
            compose.onNodeWithText(appText(R.string.all_day_memory)).performClick()
            compose.onNodeWithText(appText(R.string.note_cards)).performClick()
            compose.runOnIdle { assertTrue(memoriesOpened); assertTrue(notesOpened); assertTrue(AmbientRecorder.state.value.recording) }
        } finally { compose.runOnIdle { AmbientRecorder.mutableState.value = previous }; root.deleteRecursively() }
    }
}
