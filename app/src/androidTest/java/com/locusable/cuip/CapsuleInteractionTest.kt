package com.locusable.cuip

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.locusable.cuip.speech.RecordingStore
import com.locusable.cuip.speech.VoiceViewModel
import com.locusable.cuip.ui.theme.CuipTheme
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class CapsuleInteractionTest {
    @get:Rule val compose = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val root = File(app.cacheDir, "capsule-test-${System.nanoTime()}").apply { mkdirs() }
    private val context = object : ContextWrapper(app) {
        override fun getFilesDir() = root
    }
    @After fun clean() { root.deleteRecursively() }

    private fun seed(id: String, text: String, category: String = "note", symbol: String = "key") {
        val directory = File(root, "recordings").apply { mkdirs() }
        File(directory, "$id.wav").writeBytes(ByteArray(76))
        val json = JSONObject().put("text", text).put("category", category)
        if (category == "item") json.put("items", JSONArray().put(JSONObject()
            .put("name", "钥匙").put("location", "玄关").put("symbol", symbol)))
        if (category == "todo") json.put("reminderText", "取快递").put("reminderAt", 1800000000000L)
        File(directory, "$id.json").writeText(json.toString())
    }

    private fun show(onShown: () -> Unit = {}, onClose: () -> Unit = {}, presentationReady: () -> Boolean = { true }) {
        runBlocking { RecordingStore.list(context) }
        val voice = VoiceViewModel(app)
        compose.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                CuipTheme { CapsuleAssistant(voice, onClose, {}, onShown, presentationReady = presentationReady()) }
            }
        }
    }

    @Test fun expandingNoteShowsContentOnlyOnceAndEmptySpaceDismisses() {
        seed("1700000000000-abc", "短笔记")
        var closed = false
        show(onClose = { closed = true })
        compose.onNodeWithText("短笔记").performClick()
        compose.onAllNodesWithText("短笔记").assertCountEquals(1)
        compose.onNodeWithContentDescription("播放语音").assertIsDisplayed()
        compose.onNodeWithText("短笔记").performClick()
        val bounds = compose.onNodeWithText("短笔记").fetchSemanticsNode().boundsInRoot
        compose.onRoot().performTouchInput { click(Offset(bounds.left - 40f, bounds.center.y)) }
        compose.waitForIdle()
        assertTrue(closed)
    }

    @Test fun itemLocationIsDisplayOnlyAndTodoKeepsTitleVisible() {
        seed("1700000000000-abc", "较早的钥匙位置", "item", "inventory_2")
        seed("1700000000001-abc", "较新的钥匙位置", "item", "key")
        seed("1700000000002-abc", "明年去取快递", "todo")
        show()
        compose.onNodeWithText("取快递").assertIsDisplayed()
        compose.onAllNodesWithText("钥匙 · 玄关")[0].performClick()
        compose.onNodeWithText("玄关", useUnmergedTree = true).assertIsDisplayed().assertHasNoClickAction()
        compose.onAllNodesWithContentDescription("归档钥匙").assertCountEquals(0)
    }

    @Test fun olderLongExpandedNoteStartsAtItsBeginningAndCanReachPlayback() {
        val text = "正文开头。" + "这是用于验证长内容滚动和展开位置的笔记。".repeat(100)
        seed("1700000000000-abc", text)
        seed("1700000000001-abc", "更新的笔记一")
        seed("1700000000002-abc", "更新的笔记二")
        show()
        compose.onNodeWithText(text).performClick()
        compose.onNodeWithText("笔记", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("播放语音").performScrollTo().assertIsDisplayed()
    }

    @Test fun capsuleHasNoLongPressArchiveAndExpandedCardArchivesImmediately() {
        val id = "1700000000000-abc"
        seed(id, "直接归档测试")
        show()
        val pill = compose.onNodeWithText("直接归档测试")
        assertFalse(pill.fetchSemanticsNode().config.contains(androidx.compose.ui.semantics.SemanticsActions.OnLongClick))
        val collapsedWidth = pill.fetchSemanticsNode().boundsInRoot.width
        pill.performClick()
        val expandedWidth = compose.onNodeWithText("直接归档测试").fetchSemanticsNode().boundsInRoot.width
        assertTrue(expandedWidth > collapsedWidth)
        compose.onNodeWithContentDescription("播放语音").assertIsDisplayed()
        compose.onNodeWithContentDescription("归档记录").performClick()
        compose.waitUntil(timeoutMillis = 5000) { runBlocking { RecordingStore.get(context, id)?.archived == true } }
        compose.onNodeWithText("直接归档测试").assertDoesNotExist()
    }

    @Test fun choosingColorPersistsWithoutClosingCardOrInvalidatingAnalysis() {
        val id = "1700000000000-abc"
        seed(id, "颜色测试")
        show()
        compose.onNodeWithText("颜色测试").performClick()
        compose.onNodeWithContentDescription("雾蓝").performScrollTo().performClick()
        compose.waitUntil(5000) { runBlocking { RecordingStore.get(context, id)?.colorIndex == 6 } }
        compose.onNodeWithContentDescription("雾蓝").assertIsSelected()
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("visual") == "true") Thread.sleep(30000)
        assertEquals(0, runBlocking { RecordingStore.get(context, id)!!.revision })
        runBlocking { assertTrue(RecordingStore.update(context, id, 0) { it.put("aiState", "ready") }) }
        assertEquals(6, runBlocking { RecordingStore.get(context, id)!!.colorIndex })
        compose.onNodeWithContentDescription("玫瑰").performScrollTo().performClick()
        compose.waitUntil(5000) { runBlocking { RecordingStore.get(context, id)?.colorIndex == 1 } }
        compose.onNodeWithContentDescription("玫瑰").assertIsSelected()
    }

    @Test fun toolbarFiltersAndExpandsVisibleCardsIndependently() {
        seed("1700000000000-abc", "笔记筛选测试")
        seed("1700000000001-abc", "物品筛选测试", "item")
        show()
        compose.onNodeWithContentDescription("颜色筛选").performClick()
        compose.onNodeWithContentDescription("筛选雾蓝").performClick()
        compose.onNodeWithText("钥匙 · 玄关").assertDoesNotExist()
        compose.onNodeWithText("笔记筛选测试").assertIsDisplayed()
        compose.onNodeWithContentDescription("全部展开").performClick()
        compose.onNodeWithContentDescription("播放语音").assertIsDisplayed()
        compose.onNodeWithContentDescription("全部收起").performClick()
        compose.onNodeWithContentDescription("播放语音").assertDoesNotExist()
        compose.onNodeWithContentDescription("全部颜色").performClick()
        compose.onNodeWithText("钥匙 · 玄关").assertIsDisplayed()
        compose.onNodeWithContentDescription("全部展开").performClick()
        compose.onNodeWithContentDescription("全部收起").assertIsDisplayed()
        compose.onNodeWithContentDescription("全部收起").performClick()
        compose.onNodeWithText("钥匙 · 玄关").assertIsDisplayed()
        compose.onNodeWithText("笔记筛选测试").assertIsDisplayed()
    }

    @Test fun entryKeepsRowsAtStableHeightAndStartsOnlyAfterArrival() {
        seed("1700000000000-abc", "旧笔记")
        seed("1700000000001-abc", "新笔记")
        var shown = false
        compose.mainClock.autoAdvance = false
        var ready by mutableStateOf(false)
        show(onShown = { shown = true }, presentationReady = { ready })
        compose.waitForIdle()
        assertFalse(shown)
        compose.runOnIdle { ready = true }
        compose.mainClock.advanceTimeBy(112)
        val old = compose.onNodeWithText("旧笔记").getUnclippedBoundsInRoot()
        val recent = compose.onNodeWithText("新笔记").getUnclippedBoundsInRoot()
        assertFalse(shown)
        compose.mainClock.advanceTimeBy(320)
        val oldEnd = compose.onNodeWithText("旧笔记").getUnclippedBoundsInRoot()
        val recentEnd = compose.onNodeWithText("新笔记").getUnclippedBoundsInRoot()
        assertEquals(old.top.value, oldEnd.top.value, 1f)
        assertEquals(recent.top.value, recentEnd.top.value, 1f)
        assertEquals((old.right - oldEnd.right).value, (recent.right - recentEnd.right).value, 1f)
        assertTrue(recentEnd.top > oldEnd.top)
        assertTrue(shown)
    }
}
