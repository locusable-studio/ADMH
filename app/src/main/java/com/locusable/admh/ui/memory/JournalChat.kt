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
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.application.memory.JournalAgent
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.settings.JournalPermissions
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.assistant.ConversationMessageText
import com.locusable.admh.ui.assistant.PreparedMarkdown
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val CHAT_PAGE_SIZE = 50

internal data class ChatHistory(
    val revision: Long,
    val messages: List<JournalMessage>,
    val answers: Map<Long, PreparedMarkdown>,
    val more: Boolean,
) {
    fun firstPage(): ChatHistory {
        if (messages.size <= CHAT_PAGE_SIZE) return this
        val recent = messages.take(CHAT_PAGE_SIZE)
        val ids = recent.mapTo(hashSetOf()) { it.id }
        return copy(messages = recent, answers = answers.filterKeys { it in ids }, more = true)
    }

    companion object {
        suspend fun prepare(revision: Long, batch: List<JournalMessage>, limit: Int, previous: ChatHistory?): ChatHistory {
            val rows = batch.take(limit)
            val answers = buildMap {
                for (row in rows) if (!row.user) {
                    put(row.id, PreparedMarkdown.prepare(row.text, previous?.answers?.get(row.id)))
                }
            }
            return ChatHistory(revision, rows, answers, batch.size > limit)
        }
    }
}

internal class JournalChatModel : ViewModel() {
    var recentHistory: ChatHistory? = null
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<Int?>(null)
    var unsent by mutableStateOf("")
    var failedQuestion by mutableStateOf<String?>(null)
        private set
    var edits by mutableStateOf(emptyList<JournalChange>())
    var confirmation by mutableStateOf<JournalProposal?>(null)
        private set
    var proposal by mutableStateOf("")
    var target by mutableStateOf<JournalBlock?>(null)
    var choices by mutableStateOf(emptyList<String>())
    var steps by mutableStateOf(listOf<String>())
        private set
    var preview by mutableStateOf("")
        private set
    private var savedReplyRevision: Long? = null
    var asking by mutableStateOf(false)
        private set
    var stopped by mutableStateOf(false)
        private set
    private var job: Job? = null
    private fun task(block: suspend () -> Unit) {
        if (busy) return
        busy=true
        error=null
        stopped=false
        job=viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = if (asking) R.string.j_request_failed else R.string.save_failed }
            finally {
                busy = false
                asking = false
                if (savedReplyRevision == null) preview = ""
                job = null
            }
        }
    }

    fun replySaved(revision: Long, text: String, queries: List<String>) {
        savedReplyRevision = revision
        preview = text
        steps = queries.toList()
    }

    fun historyLoaded(history: ChatHistory) {
        recentHistory = history.firstPage()
        val saved = savedReplyRevision ?: return
        if (history.revision >= saved) {
            savedReplyRevision = null
            preview = ""
        }
    }
    fun stop() {
        if (!asking) return
        stopped=true
        failedQuestion=null
        job?.cancel()
    }
    fun ask(context: Context, question: String) = task {
        asking=true
        savedReplyRevision = null
        preview = ""
        unsent=""
        steps=emptyList()
        choices=emptyList()
        val queries=mutableListOf<String>()
        val autoApplyAtSend = JournalPermissions.autoApplyDangerous(context)
        val answer = try {
            if (!AiSettings.ready(context)) {
                unsent=question
                error=R.string.j_ai_missing
                return@task
            }
            if (failedQuestion != question) JournalStore.message(context,true,question)
            failedQuestion = question
            JournalAgent.ask(context, question, AiSettings.load(context), preview = { text ->
                viewModelScope.launch { if (asking) preview = text }
            }) { q ->
                queries.add(q)
                val snapshot = queries.toList()
                viewModelScope.launch { if (asking) steps = snapshot }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (failedQuestion != question) {
                failedQuestion = null
                unsent = question
            }
            throw e
        }
        failedQuestion = null
        asking=false
        handleAnswer(context, answer, queries, autoApplyAtSend)
    }

    internal suspend fun handleAnswer(context: Context, answer: JournalAgent.Answer, queries: List<String> = emptyList(),
        autoApplyAtSend: Boolean = JournalPermissions.autoApplyDangerous(context)) {
        val dangerous = answer.confirmation?.dangerous == true || answer.changes.isDangerous
        if (dangerous && autoApplyAtSend && JournalPermissions.autoApplyDangerous(context)) {
            applyChanges(context, answer.confirmation, answer.changes, queries)
            return
        }
        postReply(context, answer.text, answer.links, queries)
        confirmation=answer.confirmation
        target=answer.target
        choices=answer.choices
        edits=answer.changes
        proposal=answer.proposal
        if (target == null && proposal.isNotBlank()) saveNote(context)
    }
    private suspend fun postReply(context: Context, text: String, links: List<String>, queries: List<String>) {
        JournalStore.message(context,false,text,links,queries)
        replySaved(JournalStore.changes.value,text,queries)
    }

    fun save(context: Context) = task {
        if (confirmation != null || edits.isNotEmpty()) applyChanges(context,confirmation,edits)
        else saveNote(context)
    }

    private suspend fun applyChanges(context: Context, plan: JournalProposal?, changes: List<JournalChange>,
        queries: List<String> = emptyList()) {
        val (text, ids) = try {
            if (plan != null) {
                plan.apply(context)
                appText(R.string.j_action_saved,plan.title) to emptyList<String>()
            } else {
                val label = appText(R.string.j_batch_edit, changes.joinToString {
                    it.original.title.take(60) + " → " + (it.newTitle?.take(60) ?: appText(R.string.j_remove_entry))
                })
                appText(R.string.j_saved) to JournalStore.applyChanges(context,changes,label)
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
        postReply(context,text,ids,queries)
    }
    private suspend fun saveNote(context: Context) {
        val old=target
        val draft=if(old==null) EntryDraft(proposal) else EntryDraft(proposal,old.body,old.kind,value=old.value,unit=old.unit)
        val label = if (old == null) appText(R.string.j_add_one,proposal.take(100))
            else appText(R.string.j_change_one,old.title.take(60) + " → " + proposal.take(60))
        val id=JournalStore.saveBlock(context,old,old?.at ?: System.currentTimeMillis(),draft,null,historyLabel=label)
        target=null
        proposal=""
        JournalStore.message(context,false,appText(if (old == null) R.string.j_note_saved else R.string.j_saved),listOf(id))
    }
    fun cancelConfirmation() {
        if (busy) return
        confirmation = null
        error = null
    }
    suspend fun clear(context: Context): Boolean {
        if (busy) return false
        if (!JournalStore.clear(context)) return false
        recentHistory = null
        confirmation = null
        savedReplyRevision = null
        preview = ""
        edits=emptyList()
        proposal=""
        choices=emptyList()
        target=null
        unsent=""
        failedQuestion=null
        steps=emptyList()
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
    var answering by remember { mutableStateOf(false) }
    LaunchedEffect(model.busy) {
        if (answering && !model.busy && model.error==null && !model.stopped) {
            com.locusable.admh.ui.assistant.vibrateChatFeedback(context,view,48)
        }
        answering=model.busy
    }
    val revision by JournalStore.changes.collectAsState()
    var limit by remember { mutableIntStateOf(CHAT_PAGE_SIZE) }
    var input by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(model.unsent) {
        if (model.unsent.isNotBlank()) {
            if (input.isBlank()) input = model.unsent
            model.unsent = ""
        }
    }
    var liveExpanded by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf<List<Long>>(emptyList()) }
    var history by remember { mutableStateOf(model.recentHistory?.takeIf { it.revision == revision }) }
    val messages = history?.messages.orEmpty()
    val answers = history?.answers.orEmpty()
    // Index zero is the bottom. Re-enter there even when the tab restores its draft.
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
            if (it is DragInteraction.Start && (model.asking || model.preview.isNotBlank())) readingHistory = true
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
    LaunchedEffect(revision,limit,retry) {
        try {
            val batch = SessionStore.readSnapshot(context) { db ->
                JournalStore.messages(db, limit = limit + 1)
            }
            val next = ChatHistory.prepare(revision, batch, limit, history ?: model.recentHistory)
            val newest = next.messages.firstOrNull()
            if (history != null && newest != null && newest.id != messages.firstOrNull()?.id) {
                if (awayFromLatest) unread = true
                if (newest.user || !readingHistory || !scroll.canScrollBackward) scroll.requestScrollToItem(0)
                val keepOpen = liveExpanded && !newest.user && newest.steps.isNotEmpty()
                if (keepOpen) expanded = expanded + newest.id
                if (!newest.user) liveExpanded = false
            }
            if (model.error == R.string.j_failed) model.error = null
            model.historyLoaded(next)
            history = next
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { model.error=R.string.j_failed }
    }
    LaunchedEffect(model.asking, model.choices, model.edits, model.confirmation) {
        if (model.asking) readingHistory = false
        if (model.asking || (!readingHistory && (model.choices.isNotEmpty() || model.edits.isNotEmpty() || model.confirmation != null))) {
            scroll.requestScrollToItem(0)
        }
    }
    if (model.proposal.isNotBlank() && (model.target != null || !model.busy)) {
        val cancel={ if(!model.busy) { model.proposal=""; model.target=null; model.error=null } }
        com.locusable.admh.ui.components.AppDialog(
            title=appText(if(model.target==null) R.string.save_failed else R.string.j_edit_confirm),
            onDismissRequest=cancel, dismissible = !model.busy,
            text={
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    model.target?.let { Text(it.title,style=MaterialTheme.typography.bodySmall) }
                    Text(model.proposal.displayJournalText())
                    if (model.target != null) model.error?.let { Text(appText(it),color=MaterialTheme.colorScheme.error) }
                }
            },
            dismissButton={ TextButton(cancel,enabled=!model.busy) { Text(appText(R.string.cancel)) } },
            confirmButton={ Button({ model.save(context.applicationContext) },enabled=!model.busy) { Text(appText(if (model.target == null) R.string.retry_action else R.string.save)) } }
        )
    }
    Column(Modifier.fillMaxSize().padding(padding)) {
        JournalHeader(R.string.j_chat, capture, go)
        val showGuide = history != null && messages.isEmpty() && !model.busy &&
            model.edits.isEmpty() && model.choices.isEmpty() && model.confirmation == null
        JournalProgress(history == null && model.error == null && !model.busy)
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
                            Text(appText(R.string.j_confirm_action), style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary)
                            Text(plan.title, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium)
                            if (plan.detail.isNotBlank()) Text(plan.detail, Modifier.padding(top = 6.dp),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            EditorActions(enabled = !model.busy, busy = model.busy, cancel = model::cancelConfirmation,
                                save = { model.save(context.applicationContext) })
                        }
                    }
                }
                if (model.edits.isNotEmpty()) item("changes") {
                    AppPanel {
                        Text(appText(R.string.j_confirm_changes), style = MaterialTheme.typography.titleMedium)
                        for ((original, title) in model.edits) {
                            TextButton({ go("block/" + original.id) }, shape = AppShapes.control) { Text(original.title.displayJournalText()) }
                            Text(title?.displayJournalText() ?: appText(R.string.j_remove_entry),
                                color = if (title == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        }
                        EditorActions(enabled = !model.busy, busy = model.busy,
                            cancel = { model.edits = emptyList(); model.error = null },
                            save = { model.save(context.applicationContext) })
                    }
                }
                if (model.choices.isNotEmpty()) item("choices") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        model.choices.forEach { choice ->
                            AppPill(choice, enabled = !model.busy) { liveExpanded = false; model.ask(context, choice) }
                        }
                    }
                }
                if (model.asking || model.preview.isNotBlank()) item("working") {
                    AssistantReply(model.preview, model.steps, liveExpanded, running = model.asking) {
                        liveExpanded = !liveExpanded
                    }
                }
                itemsIndexed(messages, key = { _, message -> message.id }) { index, message ->
                    val older = messages.getOrNull(index + 1)
                    Column(Modifier.fillMaxWidth()) {
                        if (older == null || !sameLocalDay(message.at, older.at)) {
                            ChatDaySeparator(message.at)
                        }
                        ChatMessage(message, answers[message.id], message.id in expanded) {
                            expanded = if (message.id in expanded) expanded - message.id else expanded + message.id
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
        if (model.proposal.isEmpty()) model.error?.let { error ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(appText(error), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
                if (error == R.string.j_failed) {
                    TextButton({ model.error = null; retry++ }) { Text(appText(R.string.retry_action)) }
                } else if (error == R.string.j_ai_missing) {
                    TextButton({ model.error = null; go("settings/profile:GENERAL") }) { Text(appText(R.string.j_ai_settings)) }
                } else if (error == R.string.j_request_failed) {
                    model.failedQuestion?.let { question ->
                        TextButton({ model.ask(context, question) }, enabled = !model.busy) {
                            Text(appText(R.string.retry_action))
                        }
                    }
                }
            }
        }
        if (model.stopped && !model.busy && model.proposal.isEmpty()) {
            AppSupportingText(appText(R.string.j_answer_stopped), Modifier.padding(top = 2.dp))
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppTextField(input, { input = it.take(4000); if (!model.busy) model.error = null },
                Modifier.weight(1f), maxLines = 5, placeholder = { Text(appText(R.string.j_ask)) })
            if (model.asking) {
                FilledIconButton({ model.stop() }, modifier = Modifier.size(56.dp), shape = AppShapes.control,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer)) {
                    AppIcon(R.drawable.ic_stop, appText(R.string.j_stop_answer))
                }
            } else {
                FilledIconButton({
                    liveExpanded = false
                    model.ask(context, input.trim())
                    input = ""
                }, modifier = Modifier.size(56.dp), shape = AppShapes.control,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.primary, disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant),
                    enabled = input.isNotBlank() && !model.busy && model.proposal.isBlank() && model.edits.isEmpty() &&
                        model.confirmation == null) {
                    AppIcon(R.drawable.ic_send, appText(R.string.j_send))
                }
            }
        }
    }
}

@Composable
internal fun ChatMessage(
    message: JournalMessage,
    prepared: PreparedMarkdown?,
    expanded: Boolean,
    detail: Boolean = false,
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
        AssistantReply(message.text, message.steps, expanded, running = false,
            prepared = prepared, time = time, toggle = toggle)
    }
}

@Composable
internal fun AssistantReply(
    text: String, steps: List<String>, expanded: Boolean, running: Boolean,
    prepared: PreparedMarkdown? = null, time: String? = null, toggle: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        if (steps.isNotEmpty() || (running && text.isBlank())) {
            ExecutionDetails(steps, expanded, running, toggle)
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
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        Text(formatChatDay(at), Modifier.semantics { heading() }, style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun ExecutionDetails(steps: List<String>, expanded: Boolean, running: Boolean = false, toggle: () -> Unit) {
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
            else Icon(painterResource(R.drawable.ic_check), null, Modifier.size(17.dp), tint = colors.onSurfaceVariant)
            AppSupportingText(if (steps.isEmpty()) appText(R.string.j_working) else appText(R.string.j_process) + " · " + steps.size,
                Modifier.weight(1f, fill = false))
            if (steps.isNotEmpty()) Icon(painterResource(R.drawable.ic_expand),
                null, Modifier.size(17.dp).rotate(angle), tint = colors.onSurfaceVariant)
        }
        if (expanded && steps.isNotEmpty()) {
            Column(Modifier.padding(start = 4.dp, bottom = 8.dp)) {
                steps.forEachIndexed { index, label ->
                    val last = running && index == steps.lastIndex
                    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column(Modifier.width(16.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Spacer(Modifier.height(7.dp))
                            Box(Modifier.size(9.dp).background(colors.primary.copy(alpha = .76f), RoundedCornerShape(50)))
                            if (!last) Spacer(Modifier.padding(top = 4.dp).width(1.dp).weight(1f)
                                .background(colors.primary.copy(alpha = .22f)))
                        }
                        Text(label, Modifier.padding(bottom = if (last) 0.dp else 12.dp),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
                if (!running) Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(painterResource(R.drawable.ic_check), null, Modifier.size(16.dp), tint = colors.primary)
                    Text(appText(R.string.j_process_done), style = MaterialTheme.typography.labelMedium, color = colors.primary)
                }
            }
        }
    }
}
