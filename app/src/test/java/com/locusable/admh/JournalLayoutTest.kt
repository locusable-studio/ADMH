package com.locusable.admh

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.TokenUsageStore
import com.locusable.admh.data.memory.EntryDraft
import com.locusable.admh.data.memory.JournalStore
import com.locusable.admh.data.memory.JournalCategories
import com.locusable.admh.application.memory.JournalTurn
import com.locusable.admh.ui.memory.ChatClient
import com.locusable.admh.ui.memory.JournalChat
import com.locusable.admh.ui.memory.JournalApp
import com.locusable.admh.ui.memory.JournalChatModel
import com.locusable.admh.ui.theme.AdmhTheme
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.awaitCancellation
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.json.JSONObject
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JournalLayoutTest {
    @get:Rule val ui = createComposeRule()

    @Test @Config(qualifiers = "zh-rCN-w320dp-h720dp")
    fun chineseChatSteering() = steer("查会议","只看昨天")

    @Test @Config(qualifiers = "en-rUS-w393dp-h852dp-night")
    fun englishChatSteering() = steer("Find meetings","Only yesterday")

    private fun steer(question: String, correction: String) {
        val app = RuntimeEnvironment.getApplication()
        AppLanguage.initialize(app)
        val folder = Files.createTempDirectory(app.filesDir.toPath(), "chat-session").toFile()
        val context = object : ContextWrapper(app) { override fun getFilesDir() = folder }
        val requests = mutableListOf<String>()
        val chat = JournalChatModel(client=object : ChatClient() {
            override suspend fun ready(context: Context) = true
            override suspend fun answer(context: Context, turn: JournalTurn, preview: (String) -> Unit,
                onPlan: () -> Unit, progress: (String) -> Unit): Nothing {
                requests.add(turn.question)
                awaitCancellation()
            }
        })
        try {
            ui.setContent {
                CompositionLocalProvider(LocalContext provides context,
                    LocalDensity provides Density(LocalDensity.current.density,1.4f)) {
                    AdmhTheme { JournalChat(chat,PaddingValues(),{},0,{}) }
                }
            }
            ui.onNode(hasSetTextAction()).performTextInput(question)
            ui.onNodeWithContentDescription(appText(R.string.j_send)).performClick()
            ui.waitUntil(6000) { ui.onAllNodesWithContentDescription(appText(R.string.j_stop_answer))
                .fetchSemanticsNodes().isNotEmpty() && requests.size == 1 }
            ui.onNodeWithText(appText(R.string.j_steer_hint)).assertIsDisplayed()
            ui.onNode(hasSetTextAction()).performTextInput(correction)
            val stop = ui.onNodeWithContentDescription(appText(R.string.j_stop_answer))
            stop.assertIsDisplayed()
            ui.onNodeWithContentDescription(appText(R.string.j_steer)).assertIsDisplayed().performTouchInput { click() }
            ui.waitUntil(6000) { ui.onAllNodesWithText(correction)
                .fetchSemanticsNodes().isNotEmpty() && requests.size == 2 }
            assertEquals(listOf(question,"$question\n$correction"),requests)
            stop.performTouchInput { click() }
            ui.waitUntil(6000) { ui.onAllNodesWithText(appText(R.string.j_answer_stopped))
                .fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(appText(R.string.j_answer_stopped)).assertIsDisplayed()
            ui.onNodeWithContentDescription(appText(R.string.j_send)).assertIsNotEnabled()
        } finally {
            RecordingDatabase.get(context).close()
            folder.deleteRecursively()
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h720dp")
    fun chineseRootPagesAtLargeTextSize() = exercise(true, false)

    @Test @Config(qualifiers = "en-rUS-w320dp-h720dp-night")
    fun englishRootPagesAtLargeTextSize() = exercise(false, false)

    @Test @Config(qualifiers = "zh-rCN-w393dp-h852dp")
    fun chineseSecondaryPages() = exercise(true, true)

    @Test @Config(qualifiers = "en-rUS-w393dp-h852dp-night")
    fun englishSecondaryPages() = exercise(false, true)

    private fun exercise(zh: Boolean, secondary: Boolean) {
        val app = RuntimeEnvironment.getApplication()
        AppLanguage.initialize(app)
        val folder = Files.createTempDirectory(app.filesDir.toPath(), "journal-style").toFile()
        val context = object : ContextWrapper(app) { override fun getFilesDir() = folder }
        val note = if (zh) "周末放映会" else "Weekend screening"
        val task = if (zh) "发送新的排期" else "Send the updated schedule"
        val item = if (zh) "备用转接头" else "Spare adapter"
        val answer = if (zh) "安排已更新为周日上午。" else "The schedule was updated to Sunday morning."
        try {
            runBlocking {
                val now = System.currentTimeMillis()
                val db = RecordingDatabase.get(context).readableDatabase
                val event = JournalStore.saveBlock(context, null, now, EntryDraft(note, if (zh) "确认场地和时间。" else "Confirmed the venue and time."), null)
                if (secondary) {
                    JournalStore.saveBlock(context, null, now, EntryDraft("Projector", "Ready"), event)
                    val sent = JournalStore.saveBlock(context, null, now, EntryDraft("Send invitations", kind = "todo"), event)
                    JournalStore.toggleTask(context, sent, JournalStore.blocks(db, id = sent).single().revision, false)
                }
                JournalStore.saveBlock(context, null, now, EntryDraft(task, kind = "todo"), null)
                JournalStore.saveBlock(context, null, now, EntryDraft(item, if (zh) "收在相机包中。" else "Inside the camera bag.", categories = setOf("items")), null)
                if (secondary) repeat(18) { index ->
                    val earlier = now - 86_400_000L - index * 60_000L
                    JournalStore.saveBlock(context, null, earlier, EntryDraft("Task $index", kind = "todo"), null)
                    JournalStore.saveBlock(context, null, earlier, EntryDraft("Item $index", categories = setOf("items")), null)
                }
                for (name in if (zh) listOf("项目进展", "日常开销", "阅读") else listOf("Projects", "Expenses", "Reading")) {
                    JournalCategories.save(context, JournalCategories.list(db), null, name, name, "work").apply(context)
                }
                JournalStore.message(context, true, if (zh) "计划有变化吗？" else "Any changes to the plan?")
                JournalStore.message(context, false, answer)
                if (secondary) for (index in 0..4) {
                    TokenUsageStore.record(context, JSONObject().put("at", now - index * 86_400_000L)
                        .put("purpose", if (index % 2 == 0) "background:organize_journal" else "background:answer_journal")
                        .put("inputTokens", 1530L * (index + 1)).put("outputTokens", 250L * (index + 1))
                        .put("cachedInputTokens", 330L * (index + 1)).put("totalTokens", 1780L * (index + 1)))
                }
            }
            val chat = JournalChatModel()
            ui.setContent {
                CompositionLocalProvider(LocalContext provides context,
                    LocalDensity provides Density(LocalDensity.current.density, if (secondary) 1f else 1.4f)) {
                    AdmhTheme { JournalApp(false, false, null, {}, {}, chat) }
                }
            }
            fun waitFor(text: String) {
                ui.waitUntil(6000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
                ui.onAllNodesWithText(text).onFirst().assertIsDisplayed()
            }
            fun nav(id: Int) = ui.onNode(hasText(appText(id)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected) and hasClickAction())
            fun verifyReselect(id: Int, first: String) {
                val row = ui.onNodeWithText(first)
                val start = row.getUnclippedBoundsInRoot()
                ui.onNode(hasScrollToIndexAction()).performScrollToIndex(15)
                row.assertIsNotDisplayed()
                nav(id).performTouchInput { click() }
                row.assertIsDisplayed()
                assertEquals(start, row.getUnclippedBoundsInRoot())
            }
            fun indicatorPixel(id: Int): androidx.compose.ui.graphics.Color {
                val image = nav(id).captureToImage().toPixelMap()
                return image[image.width / 4, image.height / 4]
            }
            waitFor(note)
            if (secondary) {
                val label = ui.onNodeWithText(task, useUnmergedTree = true)
                val bounds = label.getUnclippedBoundsInRoot()
                assertEquals(ui.onNodeWithText(note, useUnmergedTree = true).getUnclippedBoundsInRoot().left, bounds.left)
                val topic = ui.onNodeWithText("Projector", useUnmergedTree = true).getUnclippedBoundsInRoot()
                val subtask = ui.onNodeWithText("Send invitations", useUnmergedTree = true).getUnclippedBoundsInRoot()
                assertEquals(topic.left, subtask.left)
                assertTrue(topic.left > bounds.left)
                ui.onNodeWithContentDescription(appText(R.string.j_task_mark, task)).performTouchInput { click() }
                waitFor(appText(R.string.j_task_undo))
                ui.onNodeWithContentDescription(appText(R.string.j_task_reopen, task)).assertIsOn()
                assertEquals(bounds, label.getUnclippedBoundsInRoot())
                ui.onNodeWithText(appText(R.string.j_task_undo)).performClick()
                ui.waitUntil(6000) { ui.onAllNodesWithContentDescription(appText(R.string.j_task_mark, task))
                    .fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithContentDescription(appText(R.string.j_date)).performClick()
                ui.onNode(isPopup()).assertIsDisplayed()
                ui.onNode(isSelected() and hasAnyAncestor(isPopup())).performClick()
                ui.onNodeWithContentDescription(appText(R.string.j_search)).performClick()
                ui.onNode(hasSetTextAction()).performTextInput(note)
                val result = hasText(note) and hasClickAction() and !hasSetTextAction()
                ui.waitUntil(6000) { ui.onAllNodes(result).fetchSemanticsNodes().isNotEmpty() }
                ui.onNode(result).assertIsDisplayed()
                ui.onNodeWithContentDescription(appText(R.string.back)).performClick()
            }
            for (id in listOf(R.string.j_journal, R.string.j_todo, R.string.cat_title, R.string.j_chat)) nav(id).assertIsDisplayed()
            val taskInactive = indicatorPixel(R.string.j_todo)
            if (secondary) {
                val target = nav(R.string.j_todo)
                target.performTouchInput { down(center) }
                try {
                    ui.mainClock.advanceTimeBy(300)
                    nav(R.string.j_journal).assertIsSelected()
                    target.assertIsNotSelected()
                    assertEquals(taskInactive, indicatorPixel(R.string.j_todo))
                } finally {
                    target.performTouchInput { cancel() }
                }
                nav(R.string.j_journal).assertIsSelected()
            }
            nav(R.string.j_todo).performClick().assertIsSelected()
            waitFor(task)
            if (secondary) {
                verifyReselect(R.string.j_todo, task)
                val check = ui.onNodeWithContentDescription(appText(R.string.j_task_mark, task))
                check.performTouchInput { click() }
                waitFor(appText(R.string.j_task_undo))
                ui.onNodeWithText(task).assertDoesNotExist()
                ui.onNodeWithText(appText(R.string.j_task_undo)).performClick()
                waitFor(appText(R.string.j_task_open) + "  19")
                waitFor(task)
            }
            assertNotEquals(taskInactive, indicatorPixel(R.string.j_todo))
            nav(R.string.cat_title).performClick().assertIsSelected()
            waitFor(item)
            if (secondary) verifyReselect(R.string.cat_title, item)
            assertEquals(taskInactive, indicatorPixel(R.string.j_todo))
            val lastCategory = if (zh) "阅读" else "Reading"
            fun selectCategory(label: String) {
                val tab = ui.onNodeWithText(label)
                if (tab.isNotDisplayed()) tab.performScrollTo()
                tab.assertIsDisplayed().performClick().assertIsSelected()
            }
            selectCategory(lastCategory)
            waitFor(appText(R.string.cat_none_yet))
            selectCategory(appText(R.string.cat_items))
            waitFor(item)
            ui.onNodeWithText(item).performClick()
            waitFor(appText(R.string.cat_timeline))
            ui.onNodeWithContentDescription(appText(R.string.back)).performClick()
            if (secondary) {
                ui.onNodeWithContentDescription(appText(R.string.cat_manage)).performClick()
                waitFor(appText(R.string.cat_management))
                ui.onNode(hasText(appText(R.string.cat_items)) and hasAnyAncestor(isDialog())).performClick()
                waitFor(appText(R.string.cat_edit))
                val delete = ui.onNodeWithText(appText(R.string.cat_delete)).assertIsDisplayed().getUnclippedBoundsInRoot()
                val save = ui.onNodeWithText(appText(R.string.cat_save)).assertIsDisplayed().getUnclippedBoundsInRoot()
                assertTrue(delete.right < save.left)
                assertEquals((delete.top + delete.bottom).value / 2, (save.top + save.bottom).value / 2, 1f)
                val box = ui.onNode(hasContentDescription(appText(R.string.cat_box)) and hasAnyAncestor(isDialog()))
                val book = ui.onNode(hasContentDescription(appText(R.string.cat_book)) and hasAnyAncestor(isDialog()))
                val iconBounds = book.getUnclippedBoundsInRoot()
                box.assertIsSelected()
                book.performTouchInput { click() }
                book.assertIsSelected()
                box.assertIsNotSelected()
                assertEquals(iconBounds, book.getUnclippedBoundsInRoot())
                ui.onNodeWithText(appText(R.string.cat_cancel)).performClick()
                ui.onNodeWithText(appText(R.string.cat_done)).performClick()
            }
            nav(R.string.j_chat).performClick().assertIsSelected()
            waitFor(answer)
            ui.onNodeWithContentDescription(appText(R.string.settings)).performClick()
            waitFor(appText(R.string.settings_section_recording))
            ui.onNodeWithText(appText(R.string.settings_section_appearance)).performScrollTo().performClick()
            waitFor(appText(R.string.theme_mode))
            val screen = ui.onRoot().getUnclippedBoundsInRoot()
            for (id in listOf(R.string.system_theme, R.string.light, R.string.dark)) {
                val bounds = ui.onNode(hasText(appText(id)) and hasAnyAncestor(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected) and hasClickAction()), useUnmergedTree = true)
                    .assertIsDisplayed().getUnclippedBoundsInRoot()
                assertTrue(bounds.left >= screen.left && bounds.right <= screen.right)
            }
            if (secondary) {
                ui.onNodeWithContentDescription(appText(R.string.back)).performClick()
                ui.onNodeWithText(appText(R.string.token_usage)).performScrollTo().performClick()
                waitFor(appText(R.string.token_usage_total))
                ui.onNodeWithText(appText(R.string.token_usage_week)).assertIsDisplayed().performClick()
                waitFor(appText(R.string.token_usage_trend))
            }
        } finally {
            RecordingDatabase.get(context).close()
            folder.deleteRecursively()
        }
    }
}
