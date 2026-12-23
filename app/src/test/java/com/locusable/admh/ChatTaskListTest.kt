package com.locusable.admh

import android.app.Application
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.locusable.admh.data.memory.ChatPlan
import com.locusable.admh.data.memory.JournalMessage
import com.locusable.admh.ui.memory.ChatTaskList
import com.locusable.admh.ui.memory.LiveReply
import com.locusable.admh.ui.theme.AdmhDarkColors
import com.locusable.admh.ui.theme.AdmhLightColors
import com.locusable.admh.ui.theme.Typography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class ChatTaskListTest {
    @get:Rule val ui = createComposeRule()

    @Test @Config(qualifiers = "zh-rCN-w320dp-h720dp")
    fun chineseChecklist() = exercise("任务进度", listOf("读取日记", "按话题分开连续的讨论并保留原文关联", "生成摘要"),
        "两篇日记已按话题整理为三个事件，每个事件都附上了摘要。")

    @Test @Config(qualifiers = "en-rUS-w320dp-h720dp-night")
    fun englishChecklist() = exercise("Task progress", listOf("Read entries", "Separate discussions and preserve links to transcripts", "Write summaries"),
        "Both entries now contain summaries for three distinct events.")

    private fun exercise(heading: String, titles: List<String>, sentence: String) {
        AppLanguage.initialize(RuntimeEnvironment.getApplication())
        assertEquals(heading, appText(R.string.j_plan_progress))
        val first = ChatPlan(1, titles, emptyList()).recorded(ChatPlan.Result.DONE)
        val second = first.recorded(ChatPlan.Result.DONE)
        val plan = mutableStateOf(first)
        val summarizing = mutableStateOf(false)
        val summaryError = mutableStateOf(false)
        val receipt = JournalMessage(2, false, "Result A", emptyList(), listOf("Lookup A"), 1000, first)
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.4f)) {
                MaterialTheme(colorScheme = if (isSystemInDarkTheme()) AdmhDarkColors else AdmhLightColors, typography = Typography) {
                    Box(Modifier.width(280.dp)) {
                        val current = plan.value
                        val rows = if (!current.finished) listOf(receipt) else listOf(
                            receipt.copy(id = 4, text = if (current.successful) "Result C" else "Conflict",
                                steps = listOf("Lookup C"), plan = current),
                            receipt.copy(id = 3, text = "Result B", steps = listOf("Lookup B"), plan = second), receipt)
                        ChatTaskList(current, rows, emptyMap(),
                            if (current.finished) null else LiveReply(plan = current), !current.finished, false,
                            summarizing = summarizing.value, summaryError = summaryError.value)
                    }
                }
            }
        }
        val process = ui.onNodeWithText(appText(R.string.j_process))
        val progress = ui.onNodeWithText(heading)
        val completed = ui.onNodeWithText(appText(R.string.j_plan_complete,3))
        fun above(first: SemanticsNodeInteraction, second: SemanticsNodeInteraction) {
            ui.waitForIdle()
            assertTrue(first.getUnclippedBoundsInRoot().bottom <= second.getUnclippedBoundsInRoot().top)
        }
        above(process.assertIsDisplayed(), progress)
        above(progress, ui.onNodeWithText(titles[0]))
        ui.onNodeWithText("1/3").assertIsDisplayed()
        for ((index, status) in listOf(R.string.j_step_done, R.string.j_step_running, R.string.j_step_pending).withIndex()) {
            ui.onNodeWithText(titles[index]).assertIsDisplayed().assert(hasStateDescription(appText(status)))
        }
        progress.performClick()
        ui.onNodeWithText(titles[1]).assertDoesNotExist()
        ui.onNodeWithText("Lookup A").assertDoesNotExist()
        process.performClick()
        above(ui.onNodeWithText("Lookup A").assertIsDisplayed(), progress)
        ui.onNodeWithText(titles[1]).assertDoesNotExist()
        progress.performClick()
        ui.onNodeWithText("Lookup A").assertIsDisplayed()
        ui.onNodeWithText(titles[1]).assertIsDisplayed()
        ui.runOnIdle { plan.value = second.recorded(ChatPlan.Result.DONE) }
        // An older checklist without a summary has only the activity and task disclosures.
        ui.onAllNodes(hasClickAction()).assertCountEquals(2)
        ui.onNodeWithText(appText(R.string.j_plan_summary_failed)).assertDoesNotExist()
        ui.onNodeWithText("Result C").assertDoesNotExist()
        ui.runOnIdle { summarizing.value = true }
        ui.onNodeWithText(appText(R.string.j_plan_summarizing)).assertIsDisplayed()
        ui.onAllNodes(hasClickAction()).assertCountEquals(2)
        ui.onNodeWithText("Result C").assertDoesNotExist()
        ui.runOnIdle {
            summarizing.value = false
            plan.value = plan.value.copy(aiSummary = sentence)
        }
        ui.onNodeWithText(titles[0]).assertDoesNotExist()
        ui.waitUntil(5000) { ui.onAllNodesWithText(sentence).fetchSemanticsNodes().size == 1 }
        above(process, completed)
        above(completed, ui.onNodeWithText(sentence))
        process.performClick()
        above(ui.onNodeWithText("Lookup A").assertIsDisplayed(), completed)
        ui.onNodeWithText(titles[0]).assertDoesNotExist()
        process.performClick()
        completed.performClick()
        ui.onNodeWithText(titles[2]).assert(hasStateDescription(appText(R.string.j_step_done)))
        ui.onNodeWithText("Lookup A").assertDoesNotExist()
        ui.runOnIdle { plan.value = second.recorded(ChatPlan.Result.FAILED) }
        above(process, ui.onNodeWithText(appText(R.string.j_plan_done,2)))
        ui.onNodeWithText(appText(R.string.j_plan_failed,1)).assertIsDisplayed()
        ui.onNodeWithText(titles[2]).assertIsDisplayed().assert(hasStateDescription(appText(R.string.j_step_failed)))
        ui.onNodeWithText(sentence).assertDoesNotExist()
        ui.runOnIdle { plan.value = plan.value.copy(aiSummary = "Two entries were saved, but the third had changed.") }
        ui.waitUntil(5000) { ui.onAllNodesWithText("Two entries were saved", substring = true).fetchSemanticsNodes().size == 1 }
        ui.runOnIdle {
            plan.value = plan.value.copy(aiSummary = null)
            summaryError.value = true
        }
        ui.onNodeWithText(appText(R.string.j_plan_summary_failed)).assertIsDisplayed()
        ui.onAllNodes(hasClickAction()).assertCountEquals(2)
        process.performClick()
        ui.onNodeWithText("Lookup C").assertIsDisplayed()
    }
}
