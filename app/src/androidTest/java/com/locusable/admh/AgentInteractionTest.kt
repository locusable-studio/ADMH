package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.test.core.app.ApplicationProvider
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.settings.AgentExecutionPreferences
import com.locusable.admh.ui.settings.DangerZone
import java.nio.file.Files
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.application.conversation.ConversationController.ResumeResult
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.card.ItemLocation
import com.locusable.admh.domain.card.LedgerEntry
import com.locusable.admh.domain.card.MeasurementEntry
import com.locusable.admh.domain.conversation.ClarificationPrompt
import com.locusable.admh.domain.conversation.ClarificationQuestion
import com.locusable.admh.domain.conversation.ConversationToolStep
import com.locusable.admh.domain.conversation.OperationApproval
import com.locusable.admh.domain.conversation.QuestionReply
import com.locusable.admh.ui.assistant.ClarificationCard
import com.locusable.admh.ui.assistant.ConversationProcess
import com.locusable.admh.ui.assistant.OperationApprovalPanel
import com.locusable.admh.ui.assistant.PausedChatActions
import com.locusable.admh.ui.cards.RecordCardContent
import com.locusable.admh.ui.theme.AdmhTheme
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AgentInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun recollectionCardsUseConsistentStartAlignment() {
        val location = "In the blue box beside the bookcase"
        val duplicateTitle = "备用钥匙放在蓝盒里"
        val ledger = LedgerEntry("34.50", "expense")
        val measurement = MeasurementEntry("Desk width", "120", "cm")
        val base = CardRecord("card", File("unused"), "", 0)
        val cards = listOf(
            base.copy(title = "Power cable", text = "Choose a cable with a bent connector."),
            base.copy(category = "item", items = listOf(ItemLocation("Spare keys", location), ItemLocation("Glasses", ""))),
            base.copy(category = "item", title = duplicateTitle, memorySources = listOf("source"),
                items = listOf(ItemLocation("备用钥匙", "蓝盒里"))),
            base.copy(category = "ledger", ledgerEntry = ledger),
            base.copy(category = "measurement", measurementEntry = measurement),
            base.copy(category = "todo", reminderText = "Replace batteries"),
        )
        compose.setContent {
            AdmhTheme {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    cards.forEach { RecordCardContent(it, onArchive = {}) }
                }
            }
        }
        fun textNode(text: String) = compose.onNodeWithText(text, useUnmergedTree = true)
        fun left(text: String) = textNode(text).performScrollTo().fetchSemanticsNode().boundsInRoot.left
        val start = left("Power cable")
        listOf("Choose a cable with a bent connector.", ledger.amountLabel, measurement.metric,
            measurement.quantity, "Replace batteries").forEach { assertEquals(start, left(it), 0.5f) }
        assertEquals(left("Spare keys"), left(location), 0.5f)
        assertEquals(left("Glasses"), left(appText(R.string.missing_location)), 0.5f)
        assertEquals(left("备用钥匙"), left("蓝盒里"), 0.5f)
        textNode(duplicateTitle).assertDoesNotExist()
    }

    @Test fun dangerZoneSwitchesConfirmAndPersistIndependently() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "danger-zone-").toFile()
        val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
        try {
            compose.setContent {
                AdmhTheme { CompositionLocalProvider(LocalContext provides context) {
                    DangerZone(clearInProgress = false, onClearConversation = { false })
                } }
            }
            fun awaitSwitch(label: Int, state: ToggleableState) {
                val matcher = hasText(appText(label)) and isEnabled() and
                    SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, state)
                compose.waitUntil(5_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1 }
            }
            val dangerous = compose.onNodeWithText(appText(R.string.dangerous_operations))
            val automatic = compose.onNodeWithText(appText(R.string.automatic_execution))
            dangerous.assertIsOff()
            automatic.assertIsOff().performClick()
            compose.onNodeWithText(appText(R.string.automatic_execution_confirm)).assertIsDisplayed()
            compose.onNodeWithText(appText(R.string.cancel)).performClick()
            automatic.assertIsOff().performClick()
            compose.onNodeWithText(appText(R.string.agent_setting_enable)).performClick()
            awaitSwitch(R.string.automatic_execution, ToggleableState.On)
            assertEquals(true, AgentExecutionPreferences.isAutomatic(context))
            assertEquals(false, AgentExecutionPreferences.allowsDangerousOperations(context))
            dangerous.assertIsOff().performClick()
            compose.onNodeWithText(appText(R.string.dangerous_operations_confirm)).assertIsDisplayed()
            compose.onNodeWithText(appText(R.string.agent_setting_enable)).performClick()
            awaitSwitch(R.string.dangerous_operations, ToggleableState.On)
            assertEquals(true, AgentExecutionPreferences.allowsDangerousOperations(context))
            automatic.assertIsOn().performClick()
            awaitSwitch(R.string.automatic_execution, ToggleableState.Off)
            assertEquals(false, AgentExecutionPreferences.isAutomatic(context))
            assertEquals(true, AgentExecutionPreferences.allowsDangerousOperations(context))
            dangerous.assertIsOn()
        } finally {
            RecordStorage.database(context).close()
            root.deleteRecursively()
        }
    }

    @Test fun clearChatNeedsConfirmationAndMentionsPreservedContent() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "clear-chat-ui-").toFile()
        val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
        val clearing = mutableStateOf(false)
        val visible = mutableStateOf(true)
        var clears = 0
        try {
            compose.setContent {
                AdmhTheme { CompositionLocalProvider(LocalContext provides context) {
                    if (visible.value) DangerZone(clearInProgress = clearing.value, onClearConversation = { clears++; true })
                } }
            }
            val title = appText(R.string.clear_chat_history)
            val confirm = compose.onNode(hasText(title) and hasAnyAncestor(isDialog()))
            val action = compose.onNode(hasText(title) and !hasAnyAncestor(isDialog()))
            action.performClick()
            compose.onNodeWithText(appText(R.string.clear_chat_history_confirm)).assertIsDisplayed()
            compose.onNodeWithText(appText(R.string.clear_chat_history_warning)).assertIsDisplayed()
            compose.runOnIdle { assertEquals(0, clears) }
            compose.onNodeWithText(appText(R.string.cancel)).performClick()
            confirm.assertDoesNotExist()
            compose.runOnIdle { assertEquals(0, clears) }
            action.performClick()
            compose.runOnIdle { clearing.value = true }
            confirm.assertIsNotEnabled()
            compose.runOnIdle { visible.value = false }
            action.assertDoesNotExist()
            compose.runOnIdle { visible.value = true }
            action.assertIsNotEnabled()
            compose.runOnIdle { clearing.value = false }
            action.performClick()
            confirm.performClick()
            compose.runOnIdle { assertEquals(1, clears) }
            confirm.assertDoesNotExist()
        } finally {
            RecordStorage.database(context).close()
            root.deleteRecursively()
        }
    }

    @Test fun formerCompactCommandIsSentAsOrdinaryChatText() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "chat-text-ui-").toFile()
        val context = object : ContextWrapper(app) {
            override fun getFilesDir() = root
            override fun getNoBackupFilesDir() = root
        }
        val voice = com.locusable.admh.ui.assistant.ConversationViewModel(app, context)
        try {
            compose.setContent {
                AdmhTheme {
                    CompositionLocalProvider(LocalContext provides context) {
                        com.locusable.admh.ui.settings.SettingsScaffold { padding ->
                            com.locusable.admh.ui.assistant.AgentHomeScreen(voice, padding,
                                onOpenSettings = {}, onOpenNotes = {}, onOpenMemories = {}, onCapture = {})
                        }
                    }
                }
            }
            val send = compose.onNodeWithTag("chat-send")
            val text = "/compact session"
            val sentText = hasText(text) and !hasSetTextAction()
            val input = compose.onNodeWithTag("chat-input")
            send.assertIsNotEnabled().assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnLongClick))
            send.performTouchInput { click() }
            assertEquals(0, voice.outgoingMessages.value.size)
            val today = appText(R.string.chat_example_today)
            val item = appText(R.string.chat_example_item)
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(today) and isEnabled()).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(today).performClick()
            input.assert(hasText(today))
            send.assertIsEnabled()
            compose.onNodeWithText(item).assertIsNotEnabled()
            assertEquals(0, voice.outgoingMessages.value.size)
            input.performTextReplacement("   ")
            send.assertIsNotEnabled()
            input.performTextReplacement(text)
            compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("chat-send") and isEnabled()).fetchSemanticsNodes().size == 1 }
            kotlinx.coroutines.runBlocking { RecordStorage.mutex.lock() }
            try {
                send.performClick()
                compose.onNode(sentText).assertIsDisplayed()
                compose.onNode(hasText(text) and hasSetTextAction()).assertDoesNotExist()
                compose.onNodeWithText(appText(R.string.chat_saving)).assertIsDisplayed()
                send.assertIsNotEnabled()
            } finally {
                RecordStorage.mutex.unlock()
            }
            fun journal() = kotlinx.coroutines.runBlocking {
                SessionStore.locked(context) { db ->
                    val session = SessionStore.currentSessionLocked(context) ?: return@locked emptyList()
                    val events = SessionStore.eventsLocked(db, session)
                    List(events.length(), events::getJSONObject)
                }
            }
            compose.waitUntil(5_000) {
                voice.outgoingMessages.value.isEmpty() && compose.onAllNodes(sentText).fetchSemanticsNodes().size == 1
            }
            send.assertIsNotEnabled()
            val events = journal()
            assertEquals(listOf(text), events.filter { it.optString("role") == "user" }.map { it.getString("content") })
            assertEquals("", events.single { it.optBoolean("taskEnded") }.getString("content"))
            compose.onNode(sentText).assertExists()
            compose.onNodeWithText(appText(R.string.chat_welcome_title)).assertDoesNotExist()
            compose.onNodeWithText(today).assertDoesNotExist()
            compose.onNodeWithText(appText(R.string.chat_ai_setup_required)).assertDoesNotExist()
            kotlinx.coroutines.runBlocking { voice.clearConversation() }
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(today) and isEnabled()).fetchSemanticsNodes().size == 1 }
            compose.onNode(sentText).assertDoesNotExist()
            send.assertIsNotEnabled()
        } finally {
            RecordStorage.database(context).close()
            root.deleteRecursively()
        }
    }

    @Test fun failedChatSendKeepsBubbleAndRetriesWithoutDuplicatingIt() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "chat-retry-ui-").toFile()
        val context = object : ContextWrapper(app) {
            override fun getFilesDir() = root
            override fun getNoBackupFilesDir() = root
        }
        val voice = com.locusable.admh.ui.assistant.ConversationViewModel(app, context)
        try {
            kotlinx.coroutines.runBlocking { SessionStore.locked(context) { db ->
                db.execSQL("CREATE TRIGGER test_send_failure BEFORE INSERT ON recording BEGIN SELECT RAISE(ABORT, 'test send failure'); END")
            } }
            compose.setContent {
                AdmhTheme {
                    CompositionLocalProvider(LocalContext provides context) {
                        com.locusable.admh.ui.settings.SettingsScaffold { padding ->
                            com.locusable.admh.ui.assistant.AgentHomeScreen(voice, padding,
                                onOpenSettings = {}, onOpenNotes = {}, onOpenMemories = {}, onCapture = {})
                        }
                    }
                }
            }
            val text = "Keep this if sending fails"
            val sentText = hasText(text) and !hasSetTextAction()
            val retry = hasTestTag("chat-retry-send") and isEnabled()
            compose.onNodeWithTag("chat-input").performTextInput(text)
            compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("chat-send") and isEnabled()).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithTag("chat-send").performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(retry).fetchSemanticsNodes().size == 1 }
            compose.onNode(sentText).assertIsDisplayed()
            compose.onNodeWithText(appText(R.string.chat_send_failed)).assertIsDisplayed()
            val failedTurn = voice.outgoingMessages.value.single()
            kotlinx.coroutines.runBlocking { SessionStore.locked(context) { it.execSQL("DROP TRIGGER test_send_failure") } }
            compose.onNode(retry).performClick()
            compose.waitUntil(5_000) {
                voice.outgoingMessages.value.isEmpty() && compose.onAllNodes(sentText).fetchSemanticsNodes().size == 1
            }
            compose.onNode(sentText).assertIsDisplayed()
            compose.onNodeWithTag("chat-retry-send").assertDoesNotExist()
            val userTurns = kotlinx.coroutines.runBlocking { SessionStore.locked(context) { db ->
                val session = checkNotNull(SessionStore.currentSessionLocked(context))
                val events = SessionStore.eventsLocked(db, session)
                List(events.length(), events::getJSONObject).filter { it.optString("role") == "user" }
            } }
            assertEquals(failedTurn.id, userTurns.single().getString("turnId"))
            assertEquals(text, userTurns.single().getString("content"))

            kotlinx.coroutines.runBlocking { SessionStore.locked(context) { db ->
                db.execSQL("CREATE TRIGGER test_send_failure BEFORE INSERT ON recording BEGIN SELECT RAISE(ABORT, 'test send failure'); END")
            } }
            compose.onNodeWithTag("chat-input").performTextInput("Do not retry after clearing")
            compose.onNodeWithTag("chat-send").performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(retry).fetchSemanticsNodes().size == 1 }
            val staleTurn = voice.outgoingMessages.value.single()
            val otherHome = com.locusable.admh.ui.assistant.ConversationViewModel(app, context)
            kotlinx.coroutines.runBlocking { assertEquals(true, otherHome.clearConversation()) }
            compose.runOnIdle { assertEquals(null, voice.retryMessage(staleTurn.id)) }
            compose.waitUntil(5_000) { voice.outgoingMessages.value.isEmpty() }
            compose.onNodeWithTag("chat-retry-send").assertDoesNotExist()
        } finally {
            RecordStorage.database(context).close()
            root.deleteRecursively()
        }
    }

    @Test fun microphoneWaitShowsEnabledCaptureAndAllowsStopping() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "capture-ui-").toFile()
        val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
        val voice = com.locusable.admh.ui.assistant.ConversationViewModel(app, context)
        val capture = com.locusable.admh.capture.AmbientRecorder.mutableState
        val previous = capture.value
        var requested: Boolean? = null
        try {
            capture.value = com.locusable.admh.capture.CaptureState(com.locusable.admh.capture.CapturePhase.Waiting)
            compose.setContent {
                AdmhTheme {
                    CompositionLocalProvider(LocalContext provides context) {
                        com.locusable.admh.ui.assistant.AgentHomeScreen(voice, androidx.compose.foundation.layout.PaddingValues(),
                            onOpenSettings = {}, onOpenNotes = {}, onOpenMemories = {}, onCapture = { enabled ->
                                requested = enabled
                                capture.value = com.locusable.admh.capture.CaptureState()
                            })
                    }
                }
            }
            compose.onNodeWithText(appText(R.string.capture_waiting_status)).assertIsDisplayed()
            val toggle = compose.onNode(androidx.compose.ui.test.hasContentDescription(appText(R.string.memory_capture_label)))
            toggle.assertIsOn().assertIsEnabled().performClick()
            compose.runOnIdle { assertEquals(false, requested) }
            compose.onNodeWithText(appText(R.string.capture_off_status)).assertIsDisplayed()
            toggle.assertIsOff()
        } finally {
            capture.value = previous
            RecordStorage.database(context).close()
            root.deleteRecursively()
        }
    }

    @Test fun memoryTimelineKeepsBackgroundRetryDiagnosticsOutOfTheList() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "timeline-retry-").toFile()
        val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
        val queue = com.locusable.admh.data.memory.MemoryProcessingQueue
        val diagnostic = "Background worker diagnostic with provider details"
        try {
            kotlinx.coroutines.runBlocking {
                queue.enqueue(context, System.currentTimeMillis())
                val job = checkNotNull(queue.head(context, partition = true))
                queue.report(context, job, diagnostic)
                assertEquals(job.id to diagnostic, queue.blockedHead(context))
            }
            compose.setContent {
                AdmhTheme {
                    CompositionLocalProvider(LocalContext provides context) {
                        com.locusable.admh.ui.memory.MemoryTimelineScreen(onBack = {})
                    }
                }
            }
            compose.waitUntil(5000) {
                compose.onAllNodes(hasText(appText(R.string.memory_topics_empty))).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(appText(R.string.all_day_memory)).assertIsDisplayed()
            compose.onNodeWithText(diagnostic, substring = true).assertDoesNotExist()
        } finally {
            RecordStorage.database(context).close()
            root.deleteRecursively()
        }
    }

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

    @Test fun successfulResumeLocksBothActionsUntilThePauseRevisionChanges() {
        val revision = mutableStateOf(1)
        val result = CompletableDeferred<ResumeResult>()
        var resumes = 0
        var ends = 0
        compose.setContent {
            AdmhTheme {
                Column {
                    PausedChatActions("task", revision.value, enabled = true,
                        onResume = { resumes++; result.await() }, onEnd = { ends++ })
                }
            }
        }
        val resume = compose.onNodeWithTag("chat-resume-task")
        val end = compose.onNodeWithTag("chat-end-task")
        resume.performClick().assertIsNotEnabled()
        end.assertIsNotEnabled()
        compose.onNodeWithText(appText(R.string.chat_resuming_task)).assertIsDisplayed()

        compose.runOnIdle { result.complete(ResumeResult.RESUMED) }
        resume.assertIsNotEnabled().performTouchInput { click() }
        end.assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, resumes)
            assertEquals(0, ends)
            revision.value++
        }
        resume.assertIsEnabled()
        end.assertIsEnabled()
        compose.onNodeWithText(appText(R.string.chat_resume_task)).assertIsDisplayed()
    }

    @Test fun staleResumeLocksOldActionsWithoutShowingAnError() {
        compose.setContent {
            AdmhTheme {
                Column {
                    PausedChatActions("task", 1, enabled = true,
                        onResume = { ResumeResult.STALE }, onEnd = {})
                }
            }
        }
        compose.onNodeWithTag("chat-resume-task").performClick().assertIsNotEnabled()
        compose.onNodeWithTag("chat-end-task").assertIsNotEnabled()
        compose.onNodeWithText(appText(R.string.chat_resume_failed)).assertDoesNotExist()
        compose.onNodeWithText(appText(R.string.chat_resume_model_required)).assertDoesNotExist()
    }

    @Test fun genuineResumeFailuresShowDistinctErrorsAndAllowRetry() {
        var attempts = 0
        compose.setContent {
            AdmhTheme {
                Column {
                    PausedChatActions("task", 1, enabled = true, onResume = {
                        when (attempts++) {
                            0 -> ResumeResult.MODEL_REQUIRED
                            1 -> error("Resume failed")
                            else -> ResumeResult.RESUMED
                        }
                    }, onEnd = {})
                }
            }
        }
        val resume = compose.onNodeWithTag("chat-resume-task")
        val end = compose.onNodeWithTag("chat-end-task")
        val modelError = compose.onNodeWithText(appText(R.string.chat_resume_model_required))
        val resumeError = compose.onNodeWithText(appText(R.string.chat_resume_failed))
        resume.performClick().assertIsEnabled()
        end.assertIsEnabled()
        modelError.assertIsDisplayed()
        resume.performClick().assertIsEnabled()
        end.assertIsEnabled()
        modelError.assertDoesNotExist()
        resumeError.assertIsDisplayed()
        resume.performClick().assertIsNotEnabled()
        resumeError.assertDoesNotExist()
    }

    @Test fun processDistinguishesSkippedCallsFromFailures() {
        val expanded = mutableStateOf(false)
        val steps = listOf(
            ConversationToolStep("recall_conversation", "Invalid source", "error"),
            ConversationToolStep("recall_conversation", "Repeated page", "skipped"),
        )
        compose.setContent {
            AdmhTheme {
                Box(Modifier.width(300.dp)) {
                    ConversationProcess(steps, "", running = false, expanded = expanded.value) {
                        expanded.value = !expanded.value
                    }
                }
            }
        }
        val skipped = compose.onNodeWithText(appText(R.string.chat_tool_skipped), useUnmergedTree = true)
        val failed = compose.onNodeWithText(appText(R.string.chat_tool_failed), useUnmergedTree = true)
        skipped.assertIsDisplayed()
        failed.assertDoesNotExist()
        compose.onNodeWithTag("chat-process").performClick()
        skipped.assertIsDisplayed()
        failed.assertIsDisplayed()
    }

    @Test fun organizingHistoryReplacesThinkingAndKeepsTheLastToolVisible() {
        val compacting = mutableStateOf(true)
        val steps = listOf(ConversationToolStep("search_memory", "Budget meeting", "completed", 2))
        compose.setContent {
            AdmhTheme {
                ConversationProcess(steps, "", running = true, expanded = false, compactingHistory = compacting.value) {}
            }
        }
        val thinking = compose.onNodeWithText(appText(R.string.conversation_processing), useUnmergedTree = true)
        val organizing = compose.onNodeWithText(appText(R.string.conversation_organizing_history), useUnmergedTree = true)
        organizing.assertIsDisplayed()
        thinking.assertDoesNotExist()
        compose.onNodeWithText(appText(R.string.chat_tool_search_memory), useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { compacting.value = false }
        organizing.assertDoesNotExist()
        thinking.assertIsDisplayed()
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
