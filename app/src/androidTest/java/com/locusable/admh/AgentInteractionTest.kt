package com.locusable.admh

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.domain.conversation.ClarificationPrompt
import com.locusable.admh.domain.conversation.ClarificationQuestion
import com.locusable.admh.domain.conversation.ConversationToolStep
import com.locusable.admh.domain.conversation.OperationApproval
import com.locusable.admh.domain.conversation.QuestionReply
import com.locusable.admh.ui.assistant.ClarificationCard
import com.locusable.admh.ui.assistant.ConversationProcess
import com.locusable.admh.ui.assistant.OperationApprovalPanel
import com.locusable.admh.ui.theme.AdmhTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AgentInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun selectionAndSkipStayEditableUntilExplicitSubmit() {
        var submitted: List<QuestionReply>? = null
        val prompt = ClarificationPrompt("question", emptyList(), listOf(
            ClarificationQuestion("Which project?", options = listOf("Budget", "Release")),
            ClarificationQuestion("Which formats?", options = listOf("Notes", "Transcript"), multiple = true),
        ))
        compose.setContent {
            AdmhTheme {
                ClarificationCard(prompt, enabled = true, modifier = Modifier.width(310.dp).heightIn(max = 460.dp)) {
                    submitted = it
                }
            }
        }
        compose.onNodeWithTag("clarification-next").assertIsNotEnabled()
        compose.onNodeWithText("Budget").performClick().assertIsSelected()
        compose.onNodeWithText("Release").performClick().assertIsSelected()
        compose.runOnIdle { assertNull(submitted) }
        compose.onNodeWithTag("clarification-next").performClick()
        compose.onNodeWithText("Transcript").performClick()
        compose.onNodeWithText(appText(R.string.question_skip)).performClick()
        compose.onNodeWithText(appText(R.string.question_restore)).assertIsDisplayed()
        compose.runOnIdle { assertNull(submitted) }
        compose.onNodeWithText(appText(R.string.question_restore)).performClick()
        compose.onNodeWithText("Notes").performClick()
        compose.onNodeWithTag("clarification-next").performClick()
        compose.runOnIdle { assertEquals(listOf(QuestionReply(listOf("Release")), QuestionReply(listOf("Transcript", "Notes"))), submitted) }
    }

    @Test fun approvalListScrollsToTheLastChangeAndKeepsActionsVisible() {
        var decision: Boolean? = null
        val changes = (1..8).map { "Delete card $it — full title belonging to this specific card" }
        compose.setContent {
            AdmhTheme {
                Box(Modifier.width(310.dp)) {
                    OperationApprovalPanel(OperationApproval("approval", changes, Long.MAX_VALUE), enabled = true, maxListHeight = 112.dp) {
                        decision = it
                    }
                }
            }
        }
        compose.onNodeWithTag("operation-approval-changes").performScrollToNode(hasText(changes.last()))
        compose.onNodeWithText(changes.last()).assertIsDisplayed()
        compose.onNodeWithTag("operation-approval-apply").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(true, decision) }
    }

    @Test fun collapsedProcessShowsRunningToolAndExpandedRowsShowEachQuery() {
        val expanded = mutableStateOf(false)
        val steps = listOf(
            ConversationToolStep("search_memory", "Budget meeting", "completed", 2),
            ConversationToolStep("search_memory", "Release meeting"),
        )
        compose.setContent {
            AdmhTheme {
                Box(Modifier.width(300.dp)) {
                    ConversationProcess(steps, "", running = true, expanded = expanded.value) {
                        expanded.value = !expanded.value
                    }
                }
            }
        }
        compose.onNodeWithText(appText(R.string.chat_tool_search_memory), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(appText(R.string.chat_tool_in_progress), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("chat-process").performClick()
        compose.onNodeWithText("Budget meeting").assertIsDisplayed()
        compose.onNodeWithText("Release meeting").assertIsDisplayed()
        compose.onNodeWithText(appText(R.string.chat_tool_result_count, 2)).assertIsDisplayed()
    }
}
