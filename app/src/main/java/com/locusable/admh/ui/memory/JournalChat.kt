package com.locusable.admh.ui.memory

import android.content.Context
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import com.locusable.admh.ui.components.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.locusable.admh.ui.components.rowClick
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.application.memory.JournalAgent
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.settings.SettingsPageTitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class JournalChatModel : ViewModel() {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<Int?>(null)
    var unsent by mutableStateOf("")
    var edits by mutableStateOf(emptyList<JournalChange>())
    var proposal by mutableStateOf("")
    var target by mutableStateOf<JournalBlock?>(null)
    var choices by mutableStateOf(emptyList<String>())
    var steps by mutableStateOf(listOf<String>())
        private set
    var asking by mutableStateOf(false)
        private set
    private fun task(block: suspend () -> Unit) {
        if (busy) return
        busy=true
        error=null
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = if (asking) R.string.j_request_failed else R.string.save_failed }
            finally { busy=false; asking=false }
        }
    }
    fun ask(context: Context, question: String) = task {
        asking=true
        unsent=""
        steps=emptyList()
        choices=emptyList()
        if (!AiSettings.ready(context)) {
            unsent=question
            error=R.string.j_ai_missing
            return@task
        }
        JournalStore.message(context,true,question)
        val queries=mutableListOf<String>()
        val auto=com.locusable.admh.data.settings.JournalPermissions.automatic(context)
        val answer = try {
            JournalAgent.ask(context, question, AiSettings.load(context)) { q ->
                queries.add(q)
                val snapshot = queries.toList()
                viewModelScope.launch { steps = snapshot }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            unsent = question
            throw e
        }
        JournalStore.message(context,false,answer.text,answer.links,queries)
        asking=false
        target=answer.target
        choices=answer.choices
        edits=answer.changes
        proposal=answer.proposal
        if(auto && com.locusable.admh.data.settings.JournalPermissions.automatic(context) &&
            target==null && proposal.isNotBlank()) saveNote(context)
    }
    fun save(context: Context) = task {
        if(edits.isNotEmpty()) {
            val ids=JournalStore.applyChanges(context,edits)
            edits=emptyList()
            JournalStore.message(context,false,appText(R.string.j_saved),ids)
        } else saveNote(context)
    }
    private suspend fun saveNote(context: Context) {
        val old=target
        val draft=if(old==null) EntryDraft(proposal) else EntryDraft(proposal,old.body,old.kind,value=old.value,unit=old.unit)
        val id=JournalStore.saveBlock(context,old,old?.at ?: System.currentTimeMillis(),draft,null)
        target=null
        proposal=""
        JournalStore.message(context,false,appText(if (old == null) R.string.j_note_saved else R.string.j_saved),listOf(id))
    }
    suspend fun clear(context: Context): Boolean {
        if (busy) return false
        edits=emptyList()
        proposal=""
        choices=emptyList()
        target=null
        unsent=""
        steps=emptyList()
        error=null
        return JournalStore.clear(context)
    }
}

@Composable
internal fun JournalChat(model: JournalChatModel, padding: PaddingValues, go: (String) -> Unit) {
    val context=LocalContext.current
    val view=androidx.compose.ui.platform.LocalView.current
    var answering by remember { mutableStateOf(false) }
    LaunchedEffect(model.busy) {
        if (answering && !model.busy && model.error==null) com.locusable.admh.ui.assistant.vibrateChatFeedback(context,view,48)
        answering=model.busy
    }
    val revision by JournalStore.changes.collectAsState()
    var limit by rememberSaveable { mutableIntStateOf(50) }
    var input by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(model.unsent) {
        if (input.isBlank() && model.unsent.isNotBlank()) { input=model.unsent; model.unsent="" }
    }
    var liveExpanded by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(arrayListOf<Long>()) }
    var latest by rememberSaveable { mutableStateOf<Long?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var messages by remember { mutableStateOf(emptyList<JournalMessage>()) }
    var pages by remember { mutableStateOf(emptyList<JournalPage>()) }
    var links by remember { mutableStateOf(emptyMap<String,JournalBlock>()) }
    val scroll=rememberLazyListState()
    var follow by rememberSaveable { mutableStateOf(true) }
    var more by remember { mutableStateOf(false) }
    if (more && messages.size == limit) {
        LaunchedEffect(scroll, limit) {
            snapshotFlow { scroll.layoutInfo.visibleItemsInfo.firstOrNull()?.index }
                .first { it != null && it <= 2 }
            if (scroll.canScrollForward) follow = false
            limit += 50
        }
    }
    LaunchedEffect(revision,limit) {
        try {
            val (batch,blocks,relatedPages)=SessionStore.readSnapshot(context) { db ->
                val rows=JournalStore.messages(db,limit=limit + 1)
                val linked=rows.flatMap { it.links }.distinct().mapNotNull {
                    JournalStore.blocks(db,id=it).firstOrNull()
                }.associateBy { it.id }
                Triple(rows,linked,if(linked.isEmpty()) emptyList() else JournalStore.pages(db))
            }
            more = batch.size > limit
            val rows = batch.take(limit)
            pages=relatedPages
            val newest = rows.firstOrNull()
            if (newest != null && newest.id != latest) {
                follow = true
                scroll.requestScrollToItem(rows.size)
                val keepOpen = liveExpanded && !newest.user && newest.steps.isNotEmpty()
                if (keepOpen) expanded = ArrayList(expanded + newest.id)
                if (!newest.user) liveExpanded = false
            }
            latest = newest?.id
            loaded = true
            messages=rows
            links=blocks
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { model.error=R.string.j_failed }
    }
    LaunchedEffect(scroll) {
        scroll.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) follow = false
        }
    }
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.canScrollForward to scroll.isScrollInProgress }.collect { (moreBelow, moving) ->
            if (!moreBelow && !moving && scroll.layoutInfo.totalItemsCount > 0) follow = true
        }
    }
    LaunchedEffect(model.asking) { if (model.asking) follow = true }
    if (loaded && (messages.isNotEmpty() || model.asking)) {
        LaunchedEffect(scroll, latest, model.asking, model.choices, model.edits, follow) {
            if (!follow) return@LaunchedEffect
            snapshotFlow {
                val info = scroll.layoutInfo
                val visibleHeight = info.visibleItemsInfo.sumOf { it.size }
                Triple(info.totalItemsCount, info.viewportEndOffset, visibleHeight)
            }.collect { (count, _, _) ->
                if (count > 0 && follow && !scroll.isScrollInProgress && scroll.canScrollForward) {
                    scroll.requestScrollToItem(count - 1)
                }
            }
        }
    }
    if(model.proposal.isNotBlank()) {
        val cancel={ if(!model.busy) { model.proposal=""; model.target=null; model.error=null } }
        com.locusable.admh.ui.components.AppDialog(
            title=appText(if(model.target==null) R.string.j_proposal else R.string.j_edit_confirm),
            onDismissRequest=cancel, dismissible = !model.busy,
            text={
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    model.target?.let { Text(it.title,style=MaterialTheme.typography.bodySmall) }
                    Text(model.proposal.displayJournalText())
                    model.error?.let { Text(appText(it),color=MaterialTheme.colorScheme.error) }
                }
            },
            dismissButton={ TextButton(cancel,enabled=!model.busy) { Text(appText(R.string.cancel)) } },
            confirmButton={ Button({ model.save(context.applicationContext) },enabled=!model.busy) { Text(appText(R.string.save)) } }
        )
    }
    Column(Modifier.fillMaxSize().padding(padding)) {
        SettingsPageTitle(appText(R.string.j_chat),actions={
            IconButton({ go("search") }) { AppIcon(R.drawable.ic_search,appText(R.string.j_search)) }
            IconButton({ go("settings") }) { AppIcon(R.drawable.ic_settings,appText(R.string.settings)) }
        })
        val showGuide = loaded && messages.isEmpty() && !model.busy
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll,
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = if (showGuide) Arrangement.Center else Arrangement.spacedBy(14.dp)) {
            if (showGuide) item("guide") {
                AppEmptyState(appText(R.string.j_guide), R.drawable.ic_chat)
            }
            items(messages.asReversed(), key = { it.id }) { message ->
                if (message.user) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        Surface(Modifier.widthIn(max = 320.dp), shape = AppShapes.container,
                            color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onSurface) {
                            Text(message.text, Modifier.padding(horizontal = 15.dp, vertical = 11.dp))
                        }
                    }
                } else Column(Modifier.fillMaxWidth()) {
                    if (message.steps.isNotEmpty()) {
                        ExecutionDetails(message.steps, expanded = message.id in expanded) {
                            expanded = ArrayList(if (message.id in expanded) expanded - message.id else expanded + message.id)
                        }
                    }
                    Text("ADMH", Modifier.padding(top = 6.dp, bottom = 8.dp),
                        style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary)
                    com.locusable.admh.ui.assistant.ConversationMessageText(message.text, false,
                        style = MaterialTheme.typography.bodyLarge, highlightVocabulary = true)
                    for (id in message.links) links[id]?.let { row ->
                        com.locusable.admh.ui.settings.SettingsRow(row.title.displayJournalText(),
                            memoryTime(row.at, "MM-dd HH:mm"), R.drawable.ic_notebook_text) { go("block/$id") }
                    }
                    val pageIds = message.links.flatMap { links[it]?.pages.orEmpty() }.toSet()
                    val question = messages.firstOrNull { it.user && it.id < message.id }?.text.orEmpty()
                    for (page in pages.filter { it.id in pageIds && question.contains(it.name, true) }) {
                        com.locusable.admh.ui.settings.SettingsRow(page.name, appText(R.string.j_count, page.count),
                            R.drawable.ic_files) { go("page/" + page.id) }
                    }
                }
            }
            if (model.asking) item("working") {
                ExecutionDetails(model.steps, expanded = liveExpanded, running = true) { liveExpanded = !liveExpanded }
            }
            if (model.choices.isNotEmpty()) item("choices") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    model.choices.forEach { choice ->
                        AppPill(choice, enabled = !model.busy) { liveExpanded = false; model.ask(context, choice) }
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
            if (messages.isNotEmpty() || model.asking) item("tail") { Spacer(Modifier.height(1.dp)) }
        }
        if (model.proposal.isEmpty()) model.error?.let { error ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(appText(error), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
                if (error == R.string.j_ai_missing) {
                    TextButton({ model.error = null; go("settings/profile:GENERAL") }) { Text(appText(R.string.j_ai_settings)) }
                }
            }
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppTextField(input, { input = it.take(4000); if (!model.busy) model.error = null },
                Modifier.weight(1f), maxLines = 5, placeholder = { Text(appText(R.string.j_ask)) })
            FilledIconButton({
                liveExpanded = false
                model.ask(context, input.trim())
                input = ""
            }, modifier = Modifier.size(49.dp), shape = AppShapes.floating,
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.primary, disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant),
                enabled = input.isNotBlank() && !model.busy && model.proposal.isBlank() && model.edits.isEmpty()) {
                AppIcon(R.drawable.ic_send, appText(R.string.j_send))
            }
        }
    }
}

@Composable
internal fun ExecutionDetails(steps: List<String>, expanded: Boolean, running: Boolean = false, toggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val description = appText(if (expanded) R.string.j_hide else R.string.j_expand)
    val angle by animateFloatAsState(if (expanded) 90f else 0f, tween(160), label = "stepArrow")
    Column(Modifier.fillMaxWidth().animateContentSize(tween(180))) {
        Row(Modifier.heightIn(min = 42.dp)
            .then(if (steps.isEmpty()) Modifier else Modifier.semantics { stateDescription = appText(if (expanded) R.string.j_expanded else R.string.j_collapsed) }
                .rowClick(role = Role.Button, label = description, onClick = toggle))
            .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            if (running) CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
            else Icon(painterResource(R.drawable.ic_check), null, Modifier.size(17.dp), tint = colors.primary)
            AppSupportingText(if (steps.isEmpty()) appText(R.string.j_working) else appText(R.string.j_process) + " · " + steps.size)
            if (steps.isNotEmpty()) Icon(painterResource(R.drawable.ic_chevron),
                null, Modifier.size(16.dp).rotate(angle), tint = colors.onSurfaceVariant)
        }
        if (expanded && steps.isNotEmpty()) {
            AppPanel(Modifier.padding(bottom = 8.dp)) {
                steps.forEachIndexed { index, label ->
                    val last = running && index == steps.lastIndex
                    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column(Modifier.width(16.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Spacer(Modifier.height(7.dp))
                            Box(Modifier.size(7.dp).background(colors.primary, RoundedCornerShape(50)))
                            if (!last) Spacer(Modifier.padding(top = 4.dp).width(1.dp).weight(1f)
                                .background(colors.primary.copy(alpha = .28f)))
                        }
                        Text(label, Modifier.padding(bottom = if (last) 0.dp else 12.dp),
                            style = MaterialTheme.typography.bodySmall)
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
