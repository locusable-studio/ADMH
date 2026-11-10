package com.locusable.cuip

import android.app.Application
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.locusable.cuip.application.conversation.ConversationCoordinator
import com.locusable.cuip.data.CardRepository
import com.locusable.cuip.speech.ModelState
import com.locusable.cuip.ui.assistant.CapsuleAssistant
import com.locusable.cuip.ui.assistant.VoiceViewModel
import com.locusable.cuip.ui.assistant.clarificationQuestion
import com.locusable.cuip.ui.theme.CuipTheme
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CapsuleInteractionTest {
    @get:Rule val compose = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val root = File(app.cacheDir, "capsule-test-${System.nanoTime()}").apply { mkdirs() }
    private val context = object : ContextWrapper(app) {
        override fun getFilesDir() = root
    }
    @After fun clean() { root.deleteRecursively() }

    @Test fun reopenWaitsForPreviousRecordingAndStartsOnlyOnce() {
        val voice = VoiceViewModel(app, context)
        @Suppress("UNCHECKED_CAST")
        val model = voice.models.javaClass.getDeclaredField("mutableState").apply { isAccessible = true }
            .get(voice.models) as kotlinx.coroutines.flow.MutableStateFlow<ModelState>
        @Suppress("UNCHECKED_CAST")
        val busy = voice.javaClass.getDeclaredField("mutableBusy").apply { isAccessible = true }
            .get(voice) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>
        val previousModel = model.value
        var starts = 0
        try {
            model.value = ModelState.Ready
            busy.value = true
            compose.setContent {
                CompositionLocalProvider(LocalContext provides context) {
                    CuipTheme { CapsuleAssistant(voice, {}, autoStartRequest = 1, autoListen = false,
                        onStartRecording = { starts++ }) }
                }
            }
            compose.waitForIdle()
            compose.runOnIdle { assertEquals(0, starts); busy.value = false }
            compose.waitUntil(5000) { starts == 1 }
            compose.runOnIdle { busy.value = true }
            compose.waitForIdle()
            compose.runOnIdle { busy.value = false }
            compose.waitForIdle()
            compose.runOnIdle { assertEquals(1, starts) }
        } finally {
            compose.runOnIdle { model.value = previousModel }
        }
    }

    @Test fun newConversationClearsHistoryAndWaitsForMicrophoneBeforeListeningOnce() {
        val voice = VoiceViewModel(app, context)
        @Suppress("UNCHECKED_CAST")
        val model = voice.models.javaClass.getDeclaredField("mutableState").apply { isAccessible = true }
            .get(voice.models) as kotlinx.coroutines.flow.MutableStateFlow<ModelState>
        @Suppress("UNCHECKED_CAST")
        val busy = voice.javaClass.getDeclaredField("mutableBusy").apply { isAccessible = true }
            .get(voice) as kotlinx.coroutines.flow.MutableStateFlow<Boolean>
        val previousModel = model.value
        var starts = 0
        val source = JSONObject().put("id", "completed").put("createdAt", System.currentTimeMillis()).put("text", "上次语音")
        ConversationCoordinator.notifyOperation(context, source, "上次回复")
        try {
            model.value = ModelState.Ready
            busy.value = true
            compose.setContent {
                CompositionLocalProvider(LocalContext provides context) {
                    CuipTheme { CapsuleAssistant(voice, {}, autoListen = false, onStartRecording = { starts++ }) }
                }
            }
            compose.waitUntil(5000) { compose.onAllNodesWithContentDescription(appText(R.string.new_conversation)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(appText(R.string.new_conversation)).performClick()
            compose.runOnIdle {
                assertEquals(0, starts)
                assertTrue(ConversationCoordinator.messages(context).isEmpty())
                busy.value = false
            }
            compose.waitUntil(5000) { starts == 1 }
            compose.onNodeWithText("上次回复").assertDoesNotExist()
            compose.runOnIdle { busy.value = true }
            compose.runOnIdle { busy.value = false }
            compose.runOnIdle { assertEquals(1, starts) }
        } finally { compose.runOnIdle { model.value = previousModel } }
    }

    private fun seed(id: String, text: String, category: String = "note", symbol: String = "key") {
        val directory = File(root, "recordings").apply { mkdirs() }
        File(directory, "$id.wav").writeBytes(ByteArray(76))
        val json = JSONObject().put("text", text).put("category", category)
        if (category == "item") json.put("items", JSONArray().put(JSONObject()
            .put("name", "钥匙").put("location", "玄关").put("symbol", symbol)))
        if (category == "todo") json.put("reminderText", "提醒用户取快递").put("reminderAt", 1800000000000L)
        File(directory, "$id.json").writeText(json.toString())
    }

    private fun show(onShown: () -> Unit = {}, onClose: () -> Unit = {}, presentationReady: () -> Boolean = { true }) {
        runBlocking { CardRepository.list(context) }
        val voice = VoiceViewModel(app, context)
        compose.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                CuipTheme { CapsuleAssistant(voice, onClose, onShown, presentationReady = presentationReady()) }
            }
        }
        compose.waitUntil(5000) {
            runCatching { compose.onAllNodes(isRoot()).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
        }
    }

    @Test fun settingsIsReachableWhenThereAreNoCards() {
        var opened = false
        val voice = VoiceViewModel(app, context)
        compose.setContent {
            CuipTheme { CapsuleAssistant(voice, {}, onOpenSettings = { opened = true }) }
        }
        val settings = compose.onNodeWithContentDescription(appText(R.string.settings)).assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.archive_all)).assertDoesNotExist()
        compose.mainClock.autoAdvance = false
        settings.performClick()
        compose.mainClock.advanceTimeBy(80)
        compose.runOnIdle { assertFalse(opened) }
        compose.mainClock.advanceTimeBy(250)
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { assertTrue(opened) }
    }

    @Test fun longConversationLeavesCapsuleVisibleInShortWindow() {
        seed("1700000000000-abc", "已完成的笔记")
        val pendingId = "1700000000001-abc"
        seed(pendingId, "这是尚未整理完的长对话。".repeat(100))
        runBlocking {
            CardRepository.update(context, pendingId) {
                it.put("aiState", "needs_confirmation")
                it.put("intakeReview", JSONObject().put("issue", "time"))
            }
            CardRepository.list(context)
        }
        val voice = VoiceViewModel(app, context)
        var dismissed = false
        compose.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                CuipTheme {
                    Box(Modifier.size(320.dp, 340.dp)) {
                        CapsuleAssistant(voice, { dismissed = true }, onStartRecording = {})
                    }
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("intake-conversation").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("已完成的笔记").assertIsDisplayed()
        compose.onNodeWithTag("intake-conversation").assertIsDisplayed()
        compose.onNodeWithText(clarificationQuestion("time")).assertIsDisplayed()
        compose.onNodeWithTag("intake-conversation").assertHasClickAction().performClick()
        compose.onNodeWithText("已完成的笔记").assertIsDisplayed()
        compose.runOnIdle { assertFalse(dismissed) }
        val bitmap = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.externalCacheDir, "capsule-unified.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun expandingNoteShowsContentOnlyOnceAndEmptySpaceDismisses() {
        seed("1700000000000-abc", "短笔记")
        var closed = false
        show(onClose = { closed = true })
        compose.onNodeWithText("短笔记").performClick()
        compose.onAllNodesWithText("短笔记").assertCountEquals(1)
        compose.onNodeWithContentDescription(appText(R.string.play)).assertIsDisplayed()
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
        compose.onNodeWithText(appText(R.string.note), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.play)).performScrollTo().assertIsDisplayed()
    }

    @Test fun ordinaryCardArchivesWithoutExtraConfirmation() {
        val id = "1700000000000-abc"
        seed(id, "直接归档测试")
        show()
        compose.waitUntil(5000) { runCatching { compose.onAllNodesWithText("直接归档测试").fetchSemanticsNodes().size == 1 }.getOrDefault(false) }
        val pill = compose.onNodeWithText("直接归档测试")
        assertFalse(pill.fetchSemanticsNode().config.contains(androidx.compose.ui.semantics.SemanticsActions.OnLongClick))
        val collapsedWidth = pill.fetchSemanticsNode().boundsInRoot.width
        pill.performClick()
        val expandedWidth = compose.onNodeWithText("直接归档测试").fetchSemanticsNode().boundsInRoot.width
        assertTrue(expandedWidth > collapsedWidth)
        compose.onNodeWithContentDescription(appText(R.string.play)).assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.archive)).performClick()

        compose.waitUntil(timeoutMillis = 5000) { runBlocking { CardRepository.get(context, id)?.archived == true } }
        compose.onNodeWithText("直接归档测试").assertDoesNotExist()
        compose.onNodeWithTag("intake-conversation").assertDoesNotExist()
        assertEquals(1, runBlocking { CardRepository.list(context).size })
    }

    @Test fun manualArchiveOfFutureReminderNeverCreatesConversation() {
        val id = "1700000000000-abc"
        seed(id, "归档提醒测试", category = "todo")
        runBlocking {
            CardRepository.update(context, id) {
                it.put("reminderAt", System.currentTimeMillis() + 86400000)
                    .put("reminderState", "scheduled").put("reminderText", "归档提醒测试")
            }
            ConversationCoordinator.operationNotice.value = null
        }
        show()
        compose.waitUntil(5000) { runCatching { compose.onAllNodesWithText("归档提醒测试").fetchSemanticsNodes().size == 1 }.getOrDefault(false) }
        compose.onNodeWithText("归档提醒测试").performClick()
        compose.onNodeWithContentDescription(appText(R.string.archive)).performClick()
        compose.waitUntil(5000) { runBlocking { CardRepository.get(context, id)?.archived == true } }
        compose.onNodeWithTag("intake-conversation").assertDoesNotExist()
        runBlocking {
            assertEquals(1, CardRepository.list(context).size)
            assertNull(ConversationCoordinator.conversation(context))
            assertNull(ConversationCoordinator.operationNotice.value)
        }
    }

    @Test fun choosingColorPersistsWithoutClosingCardOrInvalidatingAnalysis() {
        val id = "1700000000000-abc"
        seed(id, "颜色测试")
        show()
        compose.onNodeWithText("颜色测试").performClick()
        compose.onNodeWithTag("record-color-toggle").performClick()
        compose.onNodeWithContentDescription(appText(R.string.color_5)).performScrollTo().performClick()
        compose.waitUntil(5000) { runBlocking { CardRepository.get(context, id)?.colorIndex == 6 } }
        compose.onNodeWithContentDescription(appText(R.string.color_5)).assertDoesNotExist()
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("visual") == "true") Thread.sleep(30000)
        assertEquals(0, runBlocking { CardRepository.get(context, id)!!.revision })
        runBlocking { assertTrue(CardRepository.update(context, id, 0) { it.put("aiState", "ready") }) }
        assertEquals(6, runBlocking { CardRepository.get(context, id)!!.colorIndex })
        compose.onNodeWithTag("record-color-toggle").performClick()
        compose.onNodeWithContentDescription(appText(R.string.color_0)).performScrollTo().performClick()
        compose.waitUntil(5000) { runBlocking { CardRepository.get(context, id)?.colorIndex == 1 } }
        compose.onNodeWithContentDescription(appText(R.string.color_0)).assertDoesNotExist()
    }

    @Test fun toolbarFiltersAndExpandsVisibleCardsIndependently() {
        seed("1700000000000-abc", "笔记筛选测试")
        seed("1700000000001-abc", "物品筛选测试", "item")
        show()
        compose.onNodeWithContentDescription(appText(R.string.filter_cards)).performClick()
        compose.onNodeWithContentDescription(appText(R.string.filter_named_color, appText(R.string.color_5))).performClick()
        compose.onNodeWithText("钥匙 · 玄关").assertDoesNotExist()
        compose.onNodeWithText("笔记筛选测试").assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.filter_card_type, appText(R.string.item))).performClick()
        compose.onNodeWithText(appText(R.string.no_filtered_records)).assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.all_colors)).performClick()
        compose.onNodeWithText("钥匙 · 玄关").assertIsDisplayed()
        compose.onNodeWithText("笔记筛选测试").assertDoesNotExist()
        compose.onNodeWithContentDescription(appText(R.string.all_card_types)).performClick()
        compose.onNodeWithContentDescription(appText(R.string.filter_named_color, appText(R.string.color_5))).performClick()
        compose.onNodeWithContentDescription(appText(R.string.expand_all)).performClick()
        compose.onNodeWithContentDescription(appText(R.string.play)).assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.collapse_all)).performClick()
        compose.onNodeWithContentDescription(appText(R.string.play)).assertDoesNotExist()
        compose.onNodeWithContentDescription(appText(R.string.all_colors)).performClick()
        compose.onNodeWithText("钥匙 · 玄关").assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.expand_all)).performClick()
        compose.onNodeWithContentDescription(appText(R.string.archive_all)).assertDoesNotExist()
        compose.onNodeWithContentDescription(appText(R.string.collapse_all)).performClick()
        compose.onNodeWithText("钥匙 · 玄关").assertIsDisplayed()
        compose.onNodeWithText("笔记筛选测试").assertIsDisplayed()
    }

    @Test fun finishedConversationIsRevealedEvenUnderAnIncompatibleFilter() {
        seed("1700000000000-abc", "已有笔记")
        val id = "1700000000001-abc"
        seed(id, "整理后的记录")
        runBlocking { CardRepository.update(context, id) { it.put("aiState", "pending").put("colorIndex", 1) } }
        show()
        compose.onNodeWithTag("intake-conversation").assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.filter_cards)).performClick()
        compose.onNodeWithContentDescription(appText(R.string.filter_named_color, appText(R.string.color_5))).performClick()
        runBlocking { CardRepository.update(context, id) { it.put("aiState", "ready") } }
        compose.onNodeWithTag("intake-conversation").assertDoesNotExist()
        compose.onNode(hasText("整理后的记录") and SemanticsMatcher("胶囊展开操作") {
            it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)?.label == appText(R.string.expand_content)
        }).assertIsDisplayed()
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
