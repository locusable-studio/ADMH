package com.locusable.admh.ui.memory

import android.content.Context
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.*
import com.locusable.admh.ui.components.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.locusable.admh.ui.components.rowClick
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.application.memory.JournalAgent
import com.locusable.admh.application.memory.JournalTurn
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import org.json.JSONObject
import com.locusable.admh.data.settings.JournalPermissions
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.assistant.ConversationMessageText
import com.locusable.admh.ui.assistant.PreparedMarkdown
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

private fun JournalReplacement.fieldLabel(): String {
    val label = appText(if (field == "title") R.string.j_replace_title else R.string.j_replace_body)
    return if (all) appText(R.string.j_replace_all,label) else label
}

private fun JournalReplacement.replacementText() = after.ifEmpty { appText(R.string.j_delete_fragment) }

internal fun JournalAgent.Answer.shouldAutoApply(enabledAtSend: Boolean, enabledNow: Boolean): Boolean {
    if (!autoApplyAllowed || choices.isNotEmpty() || enabledAtSend != enabledNow) return false
    if (newNote) return true
    return enabledNow && (confirmation != null || proposal.isNotBlank() || changes.isNotEmpty())
}

private enum class ChatAction { REPLY, APPLY, REVIEW, BLOCKED }

private fun JournalAgent.Answer.action(enabledAtSend: Boolean, enabledNow: Boolean, retrySave: Boolean): ChatAction {
    if (choices.isNotEmpty()) return if (enabledNow) ChatAction.REPLY else ChatAction.REVIEW
    if (confirmation == null && proposal.isBlank() && changes.isEmpty()) return ChatAction.REPLY
    if (!retrySave && shouldAutoApply(enabledAtSend, enabledNow)) return ChatAction.APPLY
    return if (enabledNow) ChatAction.BLOCKED else ChatAction.REVIEW
}

internal class JournalChatModel(private val state: SavedStateHandle = SavedStateHandle()) : ViewModel() {
    val timeline = ChatTimeline()
    var draft by mutableStateOf(state.get<String>("draft").orEmpty())
        private set
    private var attempt = 0L
    private var retryAnswer by mutableStateOf<Pair<JournalAgent.Answer,List<String>>?>(null)
    val canRetrySave get() = retryAnswer != null && failedQuestion != null
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<Int?>(null)
    var failedQuestion by mutableStateOf<String?>(null)
        private set
    var edits by mutableStateOf(emptyList<JournalChange>())
    var confirmation by mutableStateOf<JournalProposal?>(null)
        private set
    var proposal by mutableStateOf("")
    var target by mutableStateOf<JournalBlock?>(null)
    var choices by mutableStateOf(emptyList<String>())
    var asking by mutableStateOf(false)
        private set
    var stopped by mutableStateOf(false)
        private set
    private var job: Job? = null
    private var turn: JournalTurn? = null
    private var questionId = 0L
    private var clarificationId = 0L
    private var recoveredReply: JournalMessage? = null
    private var restored = false

    private fun rememberTurn(active: JournalTurn, stamp: String? = null) {
        val latest = timeline.history?.messages?.firstOrNull() ?: return
        state["pending_turn"] = active.checkpoint().put("question",questionId)
            .put("clarification",clarificationId).put("latest",latest.id)
            .put("at",latest.at).put("stamp",stamp).toString()
    }

    internal suspend fun recoverTurn(context: Context) {
        val saved = state.get<String>("pending_turn") ?: return
        if (busy || turn != null) return
        val data = JSONObject(saved)
        val restoredTurn = SessionStore.readSnapshot(context) { db ->
            val latest = JournalStore.messages(db,limit=1).singleOrNull() ?: return@readSnapshot null
            if (latest.id != data.getLong("latest") || latest.at != data.getLong("at")) return@readSnapshot null
            if (data.has("stamp") && JournalHistory.stamp(db) != data.getString("stamp")) return@readSnapshot null
            fun user(id: Long) = JournalStore.messages(db,id=id).singleOrNull()?.takeIf { it.user }?.text
            val original = user(data.getLong("question")) ?: return@readSnapshot null
            val active = JournalTurn.resume(original,data)
            if (data.getLong("clarification") > 0) active.clarify(user(data.getLong("clarification")) ?: return@readSnapshot null)
            active to latest.takeIf { !it.user && data.has("stamp") }
        }
        if (busy || turn != null || state.get<String>("pending_turn") != saved) return
        if (restoredTurn == null) {
            forgetTurn()
            return
        }
        questionId = data.getLong("question")
        clarificationId = data.getLong("clarification")
        turn = restoredTurn.first
        recoveredReply = restoredTurn.second
        restored = true
        failedQuestion = restoredTurn.first.question
        error = R.string.j_answer_interrupted
    }

    private fun forgetTurn() {
        state.remove<String>("pending_turn")
        turn = null
        restored = false
        recoveredReply = null
        clarificationId = 0L
    }

    private var lastReply = ""
    private var pendingReply: JournalMessage? = null
    var deleting by mutableStateOf(false)
        private set
    private fun task(block: suspend () -> Unit) {
        if (busy) return
        busy=true
        error=null
        stopped=false
        job=viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: android.database.sqlite.SQLiteException) { error = if (asking) R.string.j_local_read_failed else R.string.save_failed }
            catch (_: Exception) { error = if (asking) R.string.j_request_failed else R.string.save_failed }
            finally {
                busy = false
                asking = false
                if (timeline.live?.text.isNullOrBlank()) timeline.live = null
                job = null
            }
        }
    }

    fun stop() {
        if (!asking) return
        ++attempt
        stopped=true
        failedQuestion=null
        forgetTurn()
        job?.cancel()
    }
    fun updateDraft(text: String) {
        draft = text.take(4000)
        state["draft"] = draft
        if (!busy && !canRetrySave && error != R.string.j_failed) error = null
    }

    fun ask(context: Context, message: String? = null, retry: Boolean = false) {
        val submitted = draft.takeIf { message == null }
        val question = message ?: draft.trim()
        if (busy || hasConfirmation || question.isBlank()) return
        val resume = retry && turn != null && question == failedQuestion
        if (canRetrySave && !resume) return
        task {
            if (!(resume && canRetrySave) && !AiSettings.ready(context)) {
                error = R.string.j_ai_missing
                return@task
            }
            if (!resume) {
                val pending = turn
                val row = timeline.commit(question,user=true) { JournalStore.message(context,true,question) }
                if (draft == submitted) updateDraft("")
                retryAnswer = null
                if (pending != null && choices.isNotEmpty()) {
                    clarificationId = row.id
                    pending.clarify(question)
                    pending.history = null
                } else {
                    forgetTurn()
                    questionId = row.id
                    turn = JournalTurn(question, JournalPermissions.autoApplyDangerous(context))
                }
                choices = emptyList()
            } else if (restored) {
                val previous = checkNotNull(turn)
                turn = JournalTurn.resume(question, previous.checkpoint(), JournalPermissions.autoApplyDangerous(context))
                    .also { active -> previous.clarification?.let(active::clarify) }
                restored = false
            }
            runPending(context)
        }
    }

    private val hasConfirmation get() = confirmation != null || edits.isNotEmpty() || proposal.isNotBlank()
    val pendingConfirmation get() = turn?.takeIf { (hasConfirmation || choices.isNotEmpty()) && it.size > 1 }

    private suspend fun runPending(context: Context) {
        val pending = turn ?: return
        processTasks(context, pending)
        if (pending.finished) forgetTurn()
    }

    private suspend fun processTasks(context: Context, pending: JournalTurn) {
        var batchError: Int? = null
        pending.runPending execute@{ active ->
            rememberTurn(active)
            failedQuestion = active.question
            val saved = retryAnswer
            val queries = mutableListOf<String>()
            val answer = if (saved != null) {
                queries.addAll(saved.second)
                saved.first
            } else {
                asking = true
                val token = ++attempt
                timeline.live = LiveReply(request=token)
                fun update(transform: (LiveReply) -> LiveReply) {
                    viewModelScope.launch {
                        if (asking && turn === active && token == attempt)
                            timeline.live = timeline.live?.let(transform)
                    }
                }
                try {
                    JournalAgent.ask(context,active.question,AiSettings.load(context),turn=active,
                        preview = { text -> update { it.copy(text=text) } }) { q ->
                        queries.add(q)
                        val snapshot = queries.toList()
                        update { it.copy(steps=snapshot) }
                    }
                } finally {
                    ++attempt
                }
            }
            currentCoroutineContext().ensureActive()
            asking = false
            handleAnswer(context, answer, queries, active.autoApplyAtSend)
            failedQuestion = null
            if (hasConfirmation || choices.isNotEmpty()) {
                rememberTurn(active,SessionStore.read(context,JournalHistory::stamp))
                return@execute null
            }
            clarificationId = 0L
            if (error != null) {
                val failure = appText(requireNotNull(error))
                if (active.hasNext) {
                    batchError = error
                    error = null
                }
                JournalTurn.Outcome("failed", failure)
            } else {
                val action = answer.confirmation != null || answer.changes.isNotEmpty() || answer.proposal.isNotBlank()
                JournalTurn.Outcome(when {
                    action -> "applied"
                    else -> "answered"
                }, lastReply)
            }
        }
        if (pending.finished && error == null) error = batchError
    }

    internal suspend fun handleAnswer(context: Context, answer: JournalAgent.Answer, queries: List<String> = emptyList(),
        autoApplyAtSend: Boolean = JournalPermissions.autoApplyDangerous(context)) {
        val action = answer.action(autoApplyAtSend, JournalPermissions.autoApplyDangerous(context), retryAnswer != null)
        if (action == ChatAction.BLOCKED) {
            timeline.live = null
            retryAnswer = null
            error = if (!autoApplyAtSend) R.string.j_auto_apply_changed else R.string.j_auto_apply_failed
            return
        }
        if (action == ChatAction.APPLY) {
            if (answer.newNote) {
                saveNote(context, null, answer.proposal, answer, queries)
            } else {
                val changes = answer.target?.let { listOf(JournalChange(it, answer.proposal)) } ?: answer.changes
                applyChanges(context, answer.confirmation, changes, queries, answer)
                if (error != null) timeline.live = null
            }
            return
        }
        retryAnswer = answer to queries
        timeline.live = (timeline.live ?: LiveReply()).copy(text=answer.text,steps=queries)
        val reply = timeline.commit(answer.text) {
            val old = recoveredReply
            if (old == null) JournalStore.message(context,false,answer.text,answer.links,queries)
            else JournalStore.write(context,index=false) {
                check(JournalStore.messages(this,limit=1).singleOrNull() == old)
                JournalStore.saveMessage(this,false,answer.text,answer.links,queries,old.id)
            }
        }
        recoveredReply = null
        lastReply = answer.text
        retryAnswer = null
        if (action != ChatAction.REVIEW) return
        if (JournalPermissions.autoApplyDangerous(context)) {
            error = R.string.j_auto_apply_changed
            return
        }
        confirmation=answer.confirmation
        target=answer.target
        choices=answer.choices
        deleting=answer.deletion
        edits=answer.changes
        proposal=answer.proposal
        pendingReply = reply.takeIf { hasConfirmation }
    }

    private suspend fun commitAction(action: String, queries: List<String>, automatic: JournalAgent.Answer?,
        commit: suspend (android.database.sqlite.SQLiteDatabase.(List<String>) -> Unit) -> Unit) {
        // An action updates activity on the original model reply, never its wording.
        val prior = if (automatic == null) pendingReply else recoveredReply
        val text = automatic?.text ?: checkNotNull(prior).text
        val steps = (if (automatic == null) checkNotNull(prior).steps else queries).let { if (action in it) it else it + action }
        timeline.commit(text) {
            var saved: JournalMessage? = null
            commit { ids ->
                if (automatic != null && prior != null) check(JournalStore.messages(this,limit=1).singleOrNull() == prior)
                val links = automatic?.links ?: JournalStore.messages(this,id=checkNotNull(prior).id).single().links
                saved = JournalStore.saveMessage(this,false,text,(links + ids).distinct(),steps,prior?.id)
            }
            checkNotNull(saved)
        }
        pendingReply = null
        recoveredReply = null
        lastReply = action
    }

    fun save(context: Context) = task {
        if (!hasConfirmation) return@task
        if (confirmation != null || edits.isNotEmpty()) applyChanges(context,confirmation,edits)
        else saveNote(context, target, proposal)
        if (error == null) {
            clarificationId = 0L
            turn?.complete(JournalTurn.Outcome("applied", lastReply))
            runPending(context)
        }
    }

    fun onAutomationEnabled() {
        if (hasConfirmation || choices.isNotEmpty()) cancelConfirmation()
    }

    fun cancelConfirmation() {
        if (busy) return
        forgetTurn()
        clearConfirmation()
    }

    private fun clearConfirmation() {
        pendingReply = null
        deleting = false
        choices = emptyList()
        confirmation = null
        edits = emptyList()
        target = null
        proposal = ""
        error = null
    }

    fun skip(context: Context) {
        if (busy) return
        val active = pendingConfirmation?.takeIf { it.hasNext } ?: return
        clearConfirmation()
        task {
            clarificationId = 0L
            active.complete(JournalTurn.Outcome("cancelled", ""))
            runPending(context)
        }
    }

    private suspend fun applyChanges(context: Context, plan: JournalProposal?, changes: List<JournalChange>,
        queries: List<String> = emptyList(), automatic: JournalAgent.Answer? = null) {
        try {
            if (plan != null) {
                commitAction(plan.title,queries,automatic) { receipt ->
                    plan.apply(context) { receipt(emptyList()) }
                }
            } else {
                val label = appText(R.string.j_batch_edit, changes.joinToString { change ->
                    val title = change.original.title.take(60)
                    if (change.replacements.isEmpty()) title + " → " + (change.newTitle?.take(60) ?: appText(R.string.j_remove_entry))
                    else title + " · " + change.replacements.joinToString { edit ->
                        edit.fieldLabel() + " " + edit.before.take(60) + " → " + edit.replacementText().take(60)
                    }
                })
                commitAction(label,queries,automatic) { receipt ->
                    JournalStore.applyChanges(context,changes,label) { ids ->
                        receipt(ids)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IllegalArgumentException) {
            error = R.string.j_conflict
            return
        } catch (_: IllegalStateException) {
            error = R.string.j_conflict
            return
        }
        confirmation = null
        edits = emptyList()
        deleting = false
    }
    private suspend fun saveNote(context: Context, old: JournalBlock?, title: String,
        automatic: JournalAgent.Answer? = null, queries: List<String> = emptyList()) {
        val draft=if(old==null) EntryDraft(title) else EntryDraft(title,old.body,old.kind)
        val label = if (old == null) appText(R.string.j_add_one,title.take(100))
            else appText(R.string.j_change_one,old.title.take(60) + " → " + title.take(60))
        commitAction(label,queries,automatic) { receipt ->
            JournalStore.saveBlock(context,old,old?.at ?: System.currentTimeMillis(),draft,null,historyLabel=label) { id ->
                receipt(listOf(id))
            }
        }
        target=null
        proposal=""
    }
    suspend fun clear(context: Context): Boolean {
        if (busy) return false
        busy = true
        try {
            if (!timeline.clear(context)) return false
        } finally {
            busy = false
        }
        ++attempt
        retryAnswer = null
        pendingReply = null
        deleting = false
        forgetTurn()
        lastReply = ""
        confirmation = null
        edits=emptyList()
        proposal=""
        choices=emptyList()
        target=null
        failedQuestion=null
        error=null
        stopped=false
        return true
    }
}

@Composable
internal fun JournalChat(model: JournalChatModel, padding: PaddingValues, go: (String) -> Unit,
    reselected: Int, capture: (Boolean) -> Unit) {
    val context=LocalContext.current
    val view=androidx.compose.ui.platform.LocalView.current
    val compactIme = LocalCompactIme.current
    val keyboard = LocalSoftwareKeyboardController.current
    var answering by remember { mutableStateOf(false) }
    LaunchedEffect(model.busy) {
        if (answering && !model.busy && model.error==null && !model.stopped) {
            com.locusable.admh.ui.assistant.vibrateChatFeedback(context,view,48)
        }
        answering=model.busy
    }
    val timeline = model.timeline
    DisposableEffect(timeline) { onDispose { timeline.leave() } }
    var limit by rememberSaveable { mutableIntStateOf(CHAT_PAGE_SIZE) }
    val history = timeline.history
    val live = timeline.live
    val expanded = timeline.expanded
    val messages = history?.messages.orEmpty()
    val answers = history?.answers.orEmpty()
    val scroll = remember { LazyListState() }
    val awayFromLatest by remember(scroll) {
        derivedStateOf { scroll.firstVisibleItemIndex > 0 || scroll.firstVisibleItemScrollOffset > 0 }
    }
    var unread by remember { mutableStateOf(false) }
    var readingHistory by remember { mutableStateOf(false) }
    LaunchedEffect(awayFromLatest) {
        if (!awayFromLatest) {
            unread = false
            readingHistory = false
        }
    }
    LaunchedEffect(scroll) {
        scroll.interactionSource.interactions.collect {
            if (it is DragInteraction.Start && model.busy) readingHistory = true
        }
    }
    val initialSelection = remember { reselected }
    LaunchedEffect(reselected) {
        if (reselected == initialSelection) return@LaunchedEffect
        readingHistory = false
        unread = false
        scroll.requestScrollToItem(0)
    }
    if (history?.more == true && messages.size == limit) {
        LaunchedEffect(scroll, limit) {
            snapshotFlow {
                val info = scroll.layoutInfo
                val oldest = info.visibleItemsInfo.lastOrNull()?.index ?: -1
                info.totalItemsCount >= limit && oldest >= info.totalItemsCount - 3 && scroll.canScrollBackward
            }.first { it }
            limit += CHAT_PAGE_SIZE
        }
    }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(timeline,limit,retry) {
        JournalStore.changes.collect { revision ->
            try {
                timeline.refresh(context,revision,limit)
                model.recoverTurn(context)
                if (model.error == R.string.j_failed) model.error = null
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (model.error == null) model.error=R.string.j_failed }
        }
    }
    val newest = messages.firstOrNull()
    LaunchedEffect(newest?.id) {
        if (newest == null) return@LaunchedEffect
        if (newest.user || !readingHistory) {
            readingHistory = false
            unread = false
            scroll.requestScrollToItem(0)
        } else if (awayFromLatest) unread = true
    }
    LaunchedEffect(live?.request, model.choices, model.edits, model.confirmation) {
        if (!readingHistory && (live != null || model.choices.isNotEmpty() || model.edits.isNotEmpty() || model.confirmation != null))
            scroll.requestScrollToItem(0)
    }
    val pending = model.pendingConfirmation
    val cancel = { model.cancelConfirmation() }
    val skip: (() -> Unit)? = if (pending?.hasNext == true) ({ model.skip(context.applicationContext) }) else null
    val progress = pending?.let { appText(R.string.j_task_progress, it.index + 1, it.size) }
    if (model.proposal.isNotBlank() && (model.target != null || !model.busy)) {
        com.locusable.admh.ui.components.AppDialog(
            title=appText(when {
                model.target != null -> R.string.j_edit_confirm
                model.error != null -> R.string.save_failed
                else -> R.string.j_confirm_action
            }),
            onDismissRequest=cancel, dismissible = !model.busy,
            text={
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    progress?.let { Caption(it) }
                    model.target?.let {
                        Text(it.title.displayJournalText(), style = MaterialTheme.typography.titleMedium)
                        Caption(appText(R.string.j_replace_title))
                    }
                    Text(model.proposal.displayJournalText())
                    if (model.target != null) model.error?.let { Text(appText(it),color=MaterialTheme.colorScheme.error) }
                }
            },
            dismissButton={
                TextButton(cancel, enabled = !model.busy) {
                    Text(appText(if (skip == null) R.string.cancel else R.string.j_cancel_remaining))
                }
                if (skip != null) TextButton(skip, enabled = !model.busy) { Text(appText(R.string.j_skip_task)) }
            },
            confirmButton={ Button({ model.save(context.applicationContext) },enabled=!model.busy) { Text(appText(if (model.target == null && model.error != null) R.string.retry_action else R.string.save)) } }
        )
    }
    Column(Modifier.fillMaxSize().padding(padding)) {
        JournalHeader(R.string.j_chat, capture, go)
        val showGuide = history != null && messages.isEmpty() && live == null && !model.busy &&
            model.edits.isEmpty() && model.choices.isEmpty() && model.confirmation == null
        if (!compactIme) JournalProgress(history == null && model.error == null && !model.busy)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(Modifier.fillMaxSize(), state = scroll, reverseLayout = true,
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = if (showGuide) Arrangement.Center else Arrangement.spacedBy(14.dp, Alignment.Bottom)) {
                if (showGuide) item("guide") {
                    AppEmptyState(appText(R.string.j_guide), R.drawable.ic_chat)
                }
                model.confirmation?.let { plan ->
                    item("confirmation") {
                        AppPanel {
                            progress?.let { Caption(it) }
                            Text(appText(R.string.j_confirm_action), style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary)
                            Text(plan.title, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium)
                            if (plan.detail.isNotBlank()) Text(plan.detail, Modifier.padding(top = 6.dp),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            EditorActions(enabled = !model.busy, busy = model.busy, cancel = cancel, skip = skip,
                                deleteLabel = if (model.deleting) appText(R.string.delete) else null,
                                save = { model.save(context.applicationContext) })
                        }
                    }
                }
                if (model.edits.isNotEmpty()) item("changes") {
                    AppPanel {
                        progress?.let { Caption(it) }
                        val removed = model.edits.count { it.newTitle == null }
                        val mixed = removed in 1 until model.edits.size
                        Text(if (mixed) pluralStringResource(R.plurals.j_confirm_with_deletions, removed, removed)
                            else appText(R.string.j_confirm_changes), style = MaterialTheme.typography.titleMedium)
                        for (change in model.edits) {
                            val (original, title) = change
                            TextButton({ go("block/" + original.id) }, shape = AppShapes.control) { Text(original.title.displayJournalText()) }
                            if (change.replacements.isEmpty()) {
                                Text(title?.displayJournalText() ?: appText(R.string.j_remove_entry),
                                    color = if (title == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                            }
                            for (edit in change.replacements) {
                                Text(edit.fieldLabel(), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(edit.before + " → " + edit.replacementText(), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        EditorActions(enabled = !model.busy, busy = model.busy,
                            cancel = cancel, skip = skip,
                            deleteLabel = if (removed == 0 || mixed) null else
                                pluralStringResource(R.plurals.j_delete_entries, removed, removed),
                            save = { model.save(context.applicationContext) })
                    }
                }
                if (model.choices.isNotEmpty()) item("choices") {
                    Column {
                        progress?.let { Caption(it) }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            model.choices.forEach { choice ->
                                AppPill(choice, enabled = !model.busy) { model.ask(context, choice) }
                            }
                            if (skip != null) {
                                TextButton(skip, enabled = !model.busy) { Text(appText(R.string.j_skip_task)) }
                                TextButton(cancel, enabled = !model.busy) { Text(appText(R.string.j_cancel_remaining)) }
                            }
                        }
                    }
                }
                if (live != null) item("working-${live.request}") {
                    AssistantReply(live.text,live.steps,live.expanded,running = model.busy,
                        interrupted = !model.busy) {
                        if (timeline.live?.request == live.request)
                            timeline.live = timeline.live?.copy(expanded = !live.expanded)
                    }
                }
                itemsIndexed(messages, key = { _, message -> message.id }) { index, message ->
                    val older = messages.getOrNull(index + 1)
                    Column(Modifier.fillMaxWidth()) {
                        if (older == null || !sameLocalDay(message.at, older.at)) {
                            ChatDaySeparator(message.at)
                        }
                        ChatMessage(message, answers[message.id], message.id in expanded) {
                            timeline.toggle(message.id)
                        }
                    }
                }
            }
            if (awayFromLatest) {
                val latest = {
                    unread = false
                    readingHistory = false
                    scroll.requestScrollToItem(0)
                }
                val position = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp)
                if (unread) {
                    FilledTonalButton(onClick = latest, modifier = position) {
                        Text(appText(R.string.j_new_answer))
                    }
                } else {
                    FilledTonalIconButton(onClick = latest, modifier = position) {
                        AppIcon(R.drawable.ic_expand, appText(R.string.j_back_to_latest))
                    }
                }
            }
        }
        if (!compactIme && model.proposal.isEmpty()) model.error?.let { error ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(appText(error), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
                if (error == R.string.j_failed) {
                    TextButton({ model.error = null; retry++ }) { Text(appText(R.string.retry_action)) }
                } else if (error == R.string.j_ai_missing) {
                    TextButton({ model.error = null; go("settings/profile:GENERAL") }) { Text(appText(R.string.j_ai_settings)) }
                } else if (!model.canRetrySave && (error == R.string.j_answer_interrupted || error == R.string.j_request_failed || error == R.string.j_local_read_failed)) {
                    model.failedQuestion?.let { question ->
                        TextButton({ model.ask(context, question,retry=true) }, enabled = !model.busy) {
                            Text(appText(R.string.retry_action))
                        }
                    }
                }
            }
        }
        if (!compactIme && model.stopped && !model.busy && model.proposal.isEmpty()) {
            AppSupportingText(appText(R.string.j_answer_stopped), Modifier.padding(top = 2.dp))
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = if (compactIme) 0.dp else 8.dp)) {
            val lineHeight = with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.lineHeight.toDp() }
            val lines = ((maxHeight / 2 - 32.dp) / lineHeight).toInt().coerceIn(1, 5)
            val canSend = model.draft.isNotBlank() && !model.busy && model.proposal.isBlank() &&
                model.edits.isEmpty() && model.confirmation == null
            AppTextField(model.draft, model::updateDraft, Modifier.fillMaxWidth(),
                maxLines = lines, shape = RoundedCornerShape(26.dp),
                placeholder = {
                    Text(appText(R.string.j_ask), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                },
                trailingIcon = action@{
                    val unsaved = model.failedQuestion?.takeIf { model.canRetrySave }
                    if (unsaved != null) {
                        TextButton({ model.ask(context, unsaved, retry = true) }, enabled = !model.busy) {
                            Text(appText(R.string.j_retry_save))
                        }
                        return@action
                    }
                    val stop = model.asking
                    FilledIconButton(
                        onClick = {
                            if (compactIme) keyboard?.hide()
                            if (stop) model.stop() else model.ask(context)
                        },
                        enabled = stop || canSend, modifier = Modifier.padding(end = 4.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = if (stop) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                            contentColor = if (stop) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onPrimary,
                        ),
                    ) {
                        if (stop) AppIcon(R.drawable.ic_stop, appText(R.string.j_stop_answer))
                        else AppIcon(R.drawable.ic_send, appText(R.string.j_send))
                    }
                })
        }
    }
}

@Composable
internal fun ChatMessage(
    message: JournalMessage,
    prepared: PreparedMarkdown?,
    expanded: Boolean,
    detail: Boolean = false,
    running: Boolean = false,
    toggle: () -> Unit,
) {
    val time = if (detail) formatDayTime(message.at, dot = true) else formatClock(message.at)
    if (message.user) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            MessageBubble(self = true, modifier = Modifier.bubbleWidth(self = true)) {
                ConversationMessageText(message.text, fromUser = true,
                    style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Paragraph))
            }
            MessageTime(time, Modifier.padding(end = 5.dp))
        }
    } else {
        AssistantReply(message.text, message.steps, expanded, running = running,
            prepared = prepared, time = time, toggle = toggle)
    }
}

@Composable
internal fun AssistantReply(
    text: String, steps: List<String>, expanded: Boolean, running: Boolean,
    prepared: PreparedMarkdown? = null, time: String? = null, interrupted: Boolean = false, toggle: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        if (steps.isNotEmpty() || (running && text.isBlank())) {
            ExecutionDetails(steps, expanded, running, interrupted, toggle)
        }
        if (text.isNotBlank()) {
            ConversationMessageText(text, fromUser = false, highlightVocabulary = true,
                streaming = time == null, prepared = prepared)
            MessageTime(time.orEmpty())
        }
    }
}

@Composable
private fun MessageTime(time: String, modifier: Modifier = Modifier) {
    Text(time, modifier.padding(top = 4.dp),
        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ChatDaySeparator(at: Long) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f))
        Text(formatChatDay(at), Modifier.semantics { heading() }, style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f))
    }
}

@Composable
internal fun ExecutionDetails(steps: List<String>, expanded: Boolean, running: Boolean = false, interrupted: Boolean = false, toggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val description = appText(if (expanded) R.string.j_hide else R.string.j_expand)
    val angle by animateFloatAsState(if (expanded) 180f else 0f, tween(180), label = "stepArrow")
    Column(Modifier.fillMaxWidth().animateContentSize(tween(180))) {
        Row(Modifier.heightIn(min = 48.dp)
            .then(if (steps.isEmpty()) Modifier else Modifier.semantics { stateDescription = appText(if (expanded) R.string.j_expanded else R.string.j_collapsed) }
                .rowClick(role = Role.Button, label = description, onClick = toggle))
            .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            if (running) CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
            else if (!interrupted && !expanded) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(17.dp), tint = colors.onSurfaceVariant)
            AppSupportingText(if (steps.isEmpty()) appText(R.string.j_working) else appText(R.string.j_process) + " · " + steps.size,
                Modifier.weight(1f, fill = false))
            if (steps.isNotEmpty()) Icon(painterResource(R.drawable.ic_expand),
                null, Modifier.size(17.dp).rotate(angle), tint = colors.onSurfaceVariant)
        }
        if (expanded && steps.isNotEmpty()) {
            val dot = 9.dp
            val inset = with(LocalDensity.current) { (MaterialTheme.typography.bodySmall.lineHeight.toDp() - dot) / 2 }
            Column(Modifier.padding(start = 4.dp, bottom = 8.dp)) {
                steps.forEachIndexed { index, label ->
                    val last = running && index == steps.lastIndex
                    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column(Modifier.width(16.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Spacer(Modifier.height(inset))
                            Box(Modifier.size(dot).background(colors.primary.copy(alpha = .76f), RoundedCornerShape(50)))
                            if (!last) Spacer(Modifier.padding(top = 4.dp).width(1.dp).weight(1f)
                                .background(colors.primary.copy(alpha = .22f)))
                        }
                        Text(label, Modifier.padding(bottom = if (last) 0.dp else 12.dp),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
