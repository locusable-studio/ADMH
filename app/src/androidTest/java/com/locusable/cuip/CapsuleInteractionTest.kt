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
import com.locusable.cuip.ui.assistant.ConversationAssistant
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
@org.junit.Before fun allowMicrophone() {
    androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
        .grantRuntimePermission(app.packageName, android.Manifest.permission.RECORD_AUDIO)
}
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
                    CuipTheme { ConversationAssistant(voice, {}, autoStartRequest = 1, autoListen = false,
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
                    CuipTheme { ConversationAssistant(voice, {}, autoListen = false, onStartRecording = { starts++ }) }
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

    private fun seed(id: String, text: String) {
        val directory = File(root, "recordings").apply { mkdirs() }
        File(directory, "$id.wav").writeBytes(ByteArray(76))
        File(directory, "$id.json").writeText(JSONObject().put("text", text).put("category", "note").toString())
    }

    @Test fun assistantShowsOneSessionCardAndNeverListsSavedNotes() {
        seed("1700000000000-abc", "仅在应用中显示的笔记")
        runBlocking { CardRepository.list(context) }
        val voice = VoiceViewModel(app, context)
        compose.setContent { CuipTheme { ConversationAssistant(voice, {}, autoListen = false) } }
        compose.onNodeWithTag("assistant-session-card").assertIsDisplayed()
        compose.onNodeWithText("仅在应用中显示的笔记").assertDoesNotExist()
        compose.onNodeWithContentDescription(appText(R.string.filter_cards)).assertDoesNotExist()
        compose.onNodeWithContentDescription(appText(R.string.archive)).assertDoesNotExist()
        compose.onNodeWithText(appText(R.string.assistant_conversation_hint)).assertIsDisplayed()
    }

    @Test fun libraryAndSettingsOpenAfterDismissal() {
        var opened = false
        val voice = VoiceViewModel(app, context)
        compose.setContent { CuipTheme { ConversationAssistant(voice, {}, onOpenNotes = { opened = true }, onOpenSettings = {}) } }
        compose.onNodeWithContentDescription(appText(R.string.settings)).assertIsDisplayed()
        val notes = compose.onNodeWithContentDescription(appText(R.string.open_notes)).assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        notes.performClick()
        compose.mainClock.advanceTimeBy(80)
        compose.runOnIdle { assertFalse(opened) }
        compose.mainClock.advanceTimeBy(250)
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { assertTrue(opened) }
    }

    @Test fun shortWindowKeepsConversationAndVoiceControlReachable() {
        val id = "1700000000001-abc"
        seed(id, "尚未完成的对话。".repeat(100))
        runBlocking { CardRepository.update(context, id) {
            it.put("aiState", "needs_confirmation").put("intakeReview", JSONObject().put("issue", "time"))
        } }
        val voice = VoiceViewModel(app, context)
        @Suppress("UNCHECKED_CAST")
        val model = voice.models.javaClass.getDeclaredField("mutableState").apply { isAccessible = true }
            .get(voice.models) as kotlinx.coroutines.flow.MutableStateFlow<ModelState>
        val previous = model.value
        try {
            model.value = ModelState.Ready
            compose.setContent { CompositionLocalProvider(LocalContext provides context) { CuipTheme {
                Box(Modifier.size(320.dp, 420.dp)) { ConversationAssistant(voice, {}, autoListen = false, onStartRecording = {}) }
            } } }
            compose.onNodeWithTag("intake-conversation").assertIsDisplayed()
            compose.onNodeWithContentDescription(appText(R.string.start_recording)).assertIsDisplayed()
            compose.onNodeWithTag("intake-conversation").performClick()
            compose.onNodeWithContentDescription(appText(R.string.start_recording)).assertIsDisplayed()
            val bitmap = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            File(app.externalCacheDir, "assistant-conversation.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        } finally { compose.runOnIdle { model.value = previous } }
    }

    @Test fun closingAndReopeningKeepsHarnessProgressAndConfirmation() {
        val source = runBlocking {
            val id = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "整理项目资料", harness = true))
            val record = checkNotNull(CardRepository.get(context, id))
            val run = com.locusable.cuip.data.harness.HarnessStore.attach(context, record)
            com.locusable.cuip.data.harness.HarnessStore.pause(context, run, "请补充项目名称")
            checkNotNull(CardRepository.get(context, id))
        }
        val voice = VoiceViewModel(app, context)
        var visible by mutableStateOf(true)
        compose.setContent { CuipTheme { if (visible) ConversationAssistant(voice, { visible = false }, autoListen = false) } }
        compose.onNodeWithText("请补充项目名称").assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.close_capsules)).performClick()
        compose.waitForIdle()
        runBlocking { assertFalse(checkNotNull(CardRepository.get(context, source.id)).archived) }
        compose.runOnIdle { visible = true }
        compose.onNodeWithText("请补充项目名称").assertIsDisplayed()
    }

    @Test fun resultReferencesOpenTheExactNoteWithoutTogglingConversation() {
        var opened: String? = null
        compose.setContent { CuipTheme {
            com.locusable.cuip.ui.assistant.ConversationBubbles(listOf(
                com.locusable.cuip.ui.assistant.ConversationMessage("已整理项目笔记", false,
                    listOf(com.locusable.cuip.domain.conversation.NoteReference("note-id", "项目进展")))),
                onOpenNote = { opened = it })
        } }
        compose.onNodeWithText(appText(R.string.open_note_named, "项目进展")).performClick()
        compose.runOnIdle { assertEquals("note-id", opened) }
    }

    @Test fun completedHarnessShowsOnlyConversationAndAnExactNoteLink() {
        var savedId = ""
        runBlocking {
            val sourceId = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "整理一下项目进展", harness = true))
            var step = 0
            com.locusable.cuip.application.harness.NoteHarnessRunner(context, checkNotNull(CardRepository.get(context, sourceId)),
                com.locusable.cuip.ai.AiConfig("https://example.test/v1", "test", "scripted", true), ready = { true },
                request = { _, _, _ ->
                    val creating = step++ == 0
                    val args = if (creating) JSONObject().put("key", "capture").put("changes", JSONArray().put(JSONObject()
                        .put("operation", "create").put("content", "项目范围已确定，下一步核对预算。").put("title", "项目进展")))
                        else JSONObject().put("message", "已整理并保存项目进展。")
                    JSONObject().put("status", "completed").put("output", JSONArray().put(JSONObject().put("type", "function_call")
                        .put("call_id", "call-$step").put("name", if (creating) "apply_changes" else "finish").put("arguments", args.toString()))).toString()
                }).run()
            savedId = CardRepository.list(context).single().id
        }
        val voice = VoiceViewModel(app, context)
        @Suppress("UNCHECKED_CAST")
        val model = voice.models.javaClass.getDeclaredField("mutableState").apply { isAccessible = true }
            .get(voice.models) as kotlinx.coroutines.flow.MutableStateFlow<ModelState>
        val previous = model.value
        var opened: String? = null
        try {
            model.value = ModelState.Ready
            compose.setContent { CuipTheme { ConversationAssistant(voice, {}, autoListen = false,
                onOpenNotes = {}, onOpenNote = { opened = it }, onOpenSettings = {}) } }
            compose.onNodeWithText("已整理并保存项目进展。").assertIsDisplayed()
            compose.onNodeWithText(appText(R.string.conversation_rounds, 1)).assertIsDisplayed()
            compose.onNodeWithText("项目范围已确定，下一步核对预算。").assertDoesNotExist()
            val bitmap = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            File(app.externalCacheDir, "assistant-result.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            compose.onNodeWithText(appText(R.string.open_note_named, "项目进展")).performClick()
            compose.waitForIdle()
            compose.runOnIdle { assertEquals(savedId, opened) }
        } finally { compose.runOnIdle { model.value = previous } }
    }
}
