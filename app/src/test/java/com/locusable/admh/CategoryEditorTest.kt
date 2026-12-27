package com.locusable.admh

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import com.locusable.admh.data.memory.JournalCategory
import com.locusable.admh.ui.memory.CategoryEditor
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class, qualifiers = "en-rUS-w320dp-h720dp")
class CategoryEditorTest {
    @get:Rule val ui = createComposeRule()
    private val description get() = ui.onAllNodes(hasSetTextAction())[0]
    private val name get() = ui.onAllNodes(hasSetTextAction())[1]
    private val requests = mutableListOf<String>()

    private fun open(old: JournalCategory? = null, suggest: suspend (String) -> Pair<String, String>?) {
        AppLanguage.initialize(RuntimeEnvironment.getApplication())
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.4f)) {
                MaterialTheme {
                    CategoryEditor(old, close = {}, suggest = { _, text ->
                        requests.add(text)
                        suggest(text)
                    }) { _, _ -> error("Suggestions must not save the category") }
                }
            }
        }
        ui.waitForIdle()
    }

    private fun pause() {
        ui.mainClock.advanceTimeBy(900)
        ui.waitForIdle()
    }

    @Test fun suggestsOnceAfterTypingAndKeepsManuallySelectedIcon() {
        open { if (it == "Track books") "Reading" to "book" else "Meals" to "food" }
        ui.onNodeWithText("Suggest a name and icon").assertDoesNotExist()
        description.performTextReplacement("Track")
        ui.mainClock.advanceTimeBy(200)
        description.performTextReplacement("Track books ")
        pause()
        assertEquals(listOf("Track books"), requests)
        name.assertTextContains("Reading")
        ui.onNodeWithContentDescription("Book").assertIsSelected()
        ui.onNodeWithContentDescription("Heart").performScrollTo().performClick()
        description.performTextReplacement("Track meals")
        pause()
        name.assertTextContains("Meals")
        ui.onNodeWithContentDescription("Heart").assertIsSelected()
        ui.onNodeWithContentDescription("Book").assertIsNotSelected()
        ui.onAllNodes(isSelected() and hasAnyAncestor(isDialog())).assertCountEquals(1)
        name.performTextReplacement("My meals")
        description.performTextReplacement("Track menus")
        pause()
        assertEquals(listOf("Track books", "Track meals"), requests)
        name.assertTextContains("My meals")
    }

    @Test fun allowsSavingDuringSuggestionAndHonorsNameTypedWhileWaiting() {
        val pending = CompletableDeferred<Pair<String, String>>()
        open { pending.await() }
        description.performTextReplacement("Track books")
        pause()
        name.performTextReplacement("Shelf")
        ui.onNodeWithText("Save").assertIsEnabled()
        ui.runOnIdle { pending.complete("Library" to "book") }
        pause()
        name.assertTextContains("Shelf")
        ui.onNodeWithContentDescription("Book").assertIsSelected()
    }

    @Test fun changedDescriptionDiscardsStaleAnswersAndFailureLeavesManualEditingAvailable() {
        val pending = CompletableDeferred<Pair<String, String>>()
        open { if (it == "First") pending.await() else error("Model offline") }
        description.performTextReplacement("First")
        pause()
        description.performTextReplacement("Second")
        pause()
        ui.runOnIdle { pending.complete("Stale" to "book") }
        pause()
        assertEquals(listOf("First", "Second"), requests)
        ui.onNodeWithText("Stale").assertDoesNotExist()
        ui.onNodeWithContentDescription("Tag").assertIsSelected()
        name.performTextReplacement("Trip")
        ui.onNodeWithText("Save").assertIsEnabled()
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h720dp")
    fun editingAnExistingCategoryNeverRequestsSuggestions() {
        open(JournalCategory("reading", "借阅", "记录借出的书", "calendar")) { "读书" to "book" }
        pause()
        ui.onNodeWithText("根据描述推荐名称和图标").assertDoesNotExist()
        description.performTextReplacement("记录读完的书")
        pause()
        name.assertTextContains("借阅")
        ui.onNodeWithContentDescription("日历").assertIsSelected()
        name.performTextClearance()
        description.performTextReplacement("记录读过的书和作者")
        pause()
        ui.onNodeWithText("保存").assertIsNotEnabled()
        name.performTextReplacement("书单")
        ui.onNodeWithContentDescription("书本").performScrollTo().performClick()
        pause()
        name.assertTextContains("书单")
        ui.onNodeWithContentDescription("书本").assertIsSelected()
        ui.onNodeWithText("保存").assertIsEnabled()
        assertEquals(emptyList<String>(), requests)
    }
}
