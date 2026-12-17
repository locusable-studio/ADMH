package com.locusable.admh.ui.memory

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.locusable.admh.domain.memory.DailySummary
import com.locusable.admh.ui.assistant.ConversationMessageText
import com.locusable.admh.ui.assistant.PreparedMarkdown
import androidx.compose.ui.unit.dp
import com.locusable.admh.AppLanguage
import com.locusable.admh.R
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.appText
import com.locusable.admh.capture.AmbientRecorder
import com.locusable.admh.capture.CapturePhase
import com.locusable.admh.capture.CaptureState
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.settings.rememberFilterLowInformation
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.text.isLowInformationTranscript
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.components.*
import com.locusable.admh.ui.settings.*
import java.time.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow

private val tabs = listOf(R.string.j_journal to R.drawable.ic_notebook_text, R.string.j_raw to R.drawable.ic_text_quote,
    R.string.j_pages to R.drawable.ic_files,
    R.string.j_chat to R.drawable.ic_chat)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun JournalApp(openSettings: Boolean, openPages: Boolean, initialId: String?, capture: (Boolean) -> Unit,
    checkUpdate: () -> Unit, chat: JournalChatModel) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var root by rememberSaveable { mutableIntStateOf(if (openPages) 2 else 0) }
    var stack by rememberSaveable { mutableStateOf(arrayListOf<String>().apply {
        if (initialId != null) add(if (openPages) "page/$initialId" else "block/$initialId")
        if (openSettings) add("settings")
    }) }
    var date by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    var today by remember { mutableStateOf(LocalDate.now()) }
    var zone by remember { mutableStateOf(ZoneId.systemDefault()) }
    LaunchedEffect(Unit) {
        while (true) {
            zone = ZoneId.systemDefault()
            if (date == today.toString()) date = LocalDate.now(zone).toString()
            today = LocalDate.now(zone)
            delay(30000)
        }
    }
    val day = MemoryDay(LocalDate.parse(date),zone)
    val holder = rememberSaveableStateHolder()
    val tabSnapshots = remember { mutableMapOf<String, TabSnapshot>() }
    var chatReselected by remember { mutableIntStateOf(0) }
    val listReselected = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
    val route = stack.lastOrNull() ?: listOf("journal","raw","pages","chat")[root]
    val stateKey = if (stack.isEmpty()) route else "level:${stack.size}:$route"
    val back: () -> Unit = {
        focus.clearFocus()
        if (stack.isNotEmpty()) {
            holder.removeState(stateKey)
            stack = ArrayList(stack.dropLast(1))
        } else root = 0
    }
    val go: (String) -> Unit = { next ->
        focus.clearFocus()
        if (next.startsWith("block/") && next == stack.dropLast(1).lastOrNull()) {
            back()
        } else if (next.startsWith("date/")) {
            date = next.substringAfter('/')
        } else stack = ArrayList(stack + next)
    }
    BackHandler(stack.isNotEmpty() || root != 0, onBack=back)
    val recorder by AmbientRecorder.state.collectAsState()
    val notices = remember { SnackbarHostState() }
    LaunchedEffect(recorder.error) {
        if (recorder.error.isNotBlank()) notices.showSnackbar(recorder.error)
    }
    val showTabs = stack.isEmpty() && !WindowInsets.isImeVisible
    SettingsScaffold(onBack = back.takeIf { stack.isNotEmpty() }, hasTabBar = showTabs) { padding ->
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                holder.SaveableStateProvider(stateKey) {
                    if (route.startsWith("settings")) {
                        val target = route.substringAfter('/',"")
                        val profile = AiProfile.entries.find { "profile:"+it.name == target }
                        SettingsContent(profile,target.takeIf { it.isNotBlank() && profile == null },padding,
                            rememberScrollState(),
                            { go("settings/$it") },{ go("settings/profile:"+it.name) },checkUpdate,chat.busy,
                            { chat.clear(context) })
                    } else if (route == "chat") JournalChat(chat,padding,go,chatReselected,capture)
                    else JournalScreen(route,day,today,padding,capture,go,listReselected,tabSnapshots)
                }
                if (stack.isEmpty()) SnackbarHost(notices, Modifier.align(Alignment.BottomCenter))
            }
            if (showTabs) {
                val palette = MaterialTheme.colorScheme
                NavigationBar(containerColor = palette.surfaceContainerLow) {
                    tabs.forEachIndexed { index, (title, icon) ->
                        NavigationBarItem(
                            selected = root == index,
                            onClick = {
                                focus.clearFocus()
                                if (index == root) {
                                    if (route == "chat") chatReselected++
                                    else listReselected.tryEmit(Unit)
                                }
                                root = index
                            },
                            icon = { Icon(painterResource(icon), null, Modifier.size(22.dp)) },
                            label = { Text(appText(title), fontSize = 12.sp, lineHeight = 18.sp) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = palette.primary,
                                selectedTextColor = palette.primary,
                                indicatorColor = palette.primaryContainer,
                            ),
                        )
                    }
                }
            }
        }
    }
}

private data class TabSnapshot(
    val day: MemoryDay, val query: String, val showLowInfo: Boolean,
    val revision: Long, val rawRevision: Long, val data: Snapshot,
)

private data class Snapshot(
    val pages: List<JournalPage>, val blocks: List<JournalBlock>, val selected: JournalBlock?,
    val raw: List<MemorySegment>, val messages: List<JournalMessage>, val summary: String?,
    val outgoing: Map<String,String>, val incoming: Map<String,String>,
    val origins: Map<String,List<Pair<String,String>>>,
    val markdown: PreparedMarkdown? = null,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JournalScreen(route: String, day: MemoryDay, today: LocalDate, padding: PaddingValues, capture: (Boolean) -> Unit,
    go: (String) -> Unit, listReselected: Flow<Unit>, tabSnapshots: MutableMap<String, TabSnapshot>) {
    val context = LocalContext.current
    val type = route.substringBefore('/')
    val id = route.substringAfter('/',"")
    var query by rememberSaveable { mutableStateOf(if(type=="search") id else "") }
    var limit by rememberSaveable(route,day.date.toString(),query) { mutableIntStateOf(80) }
    var rawLimit by rememberSaveable(route,day.date.toString(),query) { mutableIntStateOf(80) }
    var chatLimit by rememberSaveable(route,query) { mutableIntStateOf(80) }
    val showLowInfo = !rememberFilterLowInformation()
    val revision by JournalStore.changes.collectAsState()
    val rawRevision by MemoryStore.changes.collectAsState()
    var snapshot by remember(day,route,query,showLowInfo) {
        mutableStateOf(tabSnapshots[route]?.takeIf {
            it.day == day && it.query == query && it.showLowInfo == showLowInfo &&
                it.revision == revision && it.rawRevision == rawRevision
        }?.data)
    }
    var error by remember(day,route,query,showLowInfo) { mutableStateOf<Int?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(route,day,revision,rawRevision,query,limit,rawLimit,chatLimit,retry,showLowInfo) {
        loading = true
        if (query.isNotBlank() && snapshot == null) delay(160)
        try {
            val queryText = query.trim()
            val rows = SessionStore.readSnapshot(context) { db ->
                val q = db.canonicalPageText(queryText)
                val pages = JournalStore.pages(db)
                val selected = if (type == "block")
                    JournalStore.blocks(db,id=id).firstOrNull() else null
                val blocks = when (type) {
                    "journal","summary" -> JournalStore.blocks(db,day.start,day.end,ascending=true,limit=Int.MAX_VALUE)
                    "block" -> JournalStore.blocks(db,descendantOf=id,ascending=true,limit=Int.MAX_VALUE)
                    "page" -> JournalStore.blocks(db,page=id,limit=limit+1)
                    "search" -> if (q.isBlank()) emptyList() else JournalStore.blocks(db,query=q,limit=limit+1)
                    else -> emptyList()
                }
                val raw = when (type) {
                    "block","sources" -> JournalStore.sources(db,id).asReversed()
                    "raw" -> {
                        val noiseFilter = if (showLowInfo) "" else " AND low_info=0"
                        val args = arrayOf(day.start.toString(), day.end.toString(), q, (rawLimit+1).toString())
                        db.rawQuery("""SELECT id FROM ambient_memory WHERE started_at>=? AND started_at<?
                            AND instr(lower(text),lower(?))>0 $noiseFilter
                            ORDER BY started_at DESC,id DESC LIMIT ?""",args).use {
                            buildList { while (it.moveToNext()) MemoryStore.read(db,it.getString(0))?.let(::add) }
                        }
                    }
                    "search" -> if (q.isBlank()) emptyList() else {
                        val args = arrayOf("0", Long.MAX_VALUE.toString(), q, (rawLimit+1).toString())
                        db.rawQuery("""SELECT id FROM ambient_memory WHERE started_at>=? AND started_at<?
                            AND instr(lower(text),lower(?))>0 ORDER BY started_at DESC,id DESC LIMIT ?""",args).use {
                            buildList { while (it.moveToNext()) MemoryStore.read(db,it.getString(0))?.let(::add) }
                        }
                    }
                    else -> emptyList()
                }
                val messages = if (type=="message") JournalStore.messages(db,id=id.toLong()) else if (type=="search" && q.isNotBlank()) JournalStore.messages(db,q,chatLimit+1) else emptyList()
                val summary = if (type=="journal" || type=="summary") db.rawQuery(
                    "SELECT content FROM journal_summary WHERE day_start=? AND NOT EXISTS (SELECT 1 FROM journal_dirty WHERE occurred_at=day_start)",arrayOf(day.start.toString())).use {
                    if (it.moveToFirst()) it.getString(0) else null
                } else null
                val outgoing = if (type == "block") JournalStore.related(db,id,false) else emptyMap()
                val incoming = if (type=="block") JournalStore.related(db,id,true) else emptyMap()
                val origins = if (type=="block") emptyMap() else raw.associate { segment ->
                    segment.id to db.rawQuery("""SELECT b.id,b.title FROM block_source s JOIN block b ON b.id=s.block_id
                        WHERE s.memory_id=? ORDER BY b.occurred_at""",arrayOf(segment.id)).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
                    }
                }
                Snapshot(pages,blocks,selected,raw,messages,summary,outgoing,incoming,origins)
            }
            val content = when (type) {
                "journal", "summary" -> rows.summary?.let {
                    DailySummary.parse(it.displayJournalText()).markdown(preview = type == "journal")
                }
                "message" -> rows.messages.firstOrNull()?.takeUnless { it.user }?.text
                else -> null
            }
            val ready = if (content == null) rows else rows.copy(
                markdown = PreparedMarkdown.prepare(content, snapshot?.markdown)
            )
            if (route == "journal" || route == "raw" || route == "pages") {
                tabSnapshots[route] = TabSnapshot(day, query, showLowInfo, revision, rawRevision, ready)
            }
            snapshot = ready
            error = null
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = R.string.j_failed }
        finally { loading = false }
    }
    val data = snapshot
    val page = data?.pages?.find { it.id==id }
    val title = when(type) {
        "message" -> R.string.j_message
        "journal" -> R.string.j_journal
        "pages","page" -> R.string.j_pages
        "block" -> R.string.j_detail
        "raw","sources" -> R.string.j_raw
        "summary" -> R.string.memory_daily_summary
        else -> R.string.j_search
    }
    Column(Modifier.fillMaxSize().padding(padding)) {
        if (type == "journal" || type == "pages" || type == "raw") JournalHeader(title, capture, go)
        else SettingsPageTitle(appText(title))
        if (type == "search" || type == "raw") {
            val hint = appText(if (type == "raw") R.string.j_raw_filter else R.string.j_search_hint)
            val focus = LocalFocusManager.current
            val inputFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) {
                if (type == "search" && query.isEmpty()) inputFocus.requestFocus()
            }
            AppTextField(query, { query = it.take(300) },
                Modifier.fillMaxWidth().padding(bottom = 4.dp).focusRequester(inputFocus),
                placeholder = { Text(hint) }, singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { focus.clearFocus() }),
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton({ query = ""; inputFocus.requestFocus() }) {
                        AppIcon(R.drawable.ic_close, appText(R.string.j_close_search))
                    } else {
                        AppIcon(R.drawable.ic_search)
                    }
                })
        }
        JournalProgress(loading && data == null)
        if (type == "journal" || type == "raw") {
            MemoryDaySelector(day.date, today, Triple(revision,rawRevision,day.zone),
                loadMarkers = { month ->
                    SessionStore.read(context) { db ->
                        JournalStore.markedDays(db, month.atDay(1), month.plusMonths(1).atDay(1), day.zone)
                    }
                }) { go("date/$it") }
        }
        val state = key(route, day.date.toString(), query) { androidx.compose.foundation.lazy.rememberLazyListState() }
        LaunchedEffect(listReselected) {
            listReselected.collect { state.requestScrollToItem(0) }
        }
        var collapsed by rememberSaveable(route, day.date.toString()) { mutableStateOf(arrayListOf<String>()) }
        if (data == null) {
            error?.let { message ->
                Column(Modifier.fillMaxWidth().weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center) {
                    JournalMeta(appText(message))
                    TextButton({ error = null; retry++ }) { Text(appText(R.string.retry_action)) }
                }
            }
            return@Column
        }
        val showTags = com.locusable.admh.data.settings.rememberShowAudioTags()
        val blocks = data.blocks
        val current = data.selected
        val term = query.trim()
        val matches = remember(type, data.pages, term) {
            when {
                type == "pages" -> data.pages
                type != "search" || term.isEmpty() -> emptyList()
                else -> data.pages.filter { page ->
                    page.name.contains(term, true) || page.description.contains(term, true) ||
                        page.aliases.any { it.contains(term, true) }
                }
            }
        }
        val emptySearch = matches.isEmpty() && blocks.isEmpty() && data.messages.isEmpty() && data.raw.isEmpty()
        val visible = remember(type, blocks, collapsed, limit) {
            when (type) {
                "journal" -> journalTree(blocks, collapsed.toSet())
                "summary" -> {
                    val ids = blocks.mapTo(hashSetOf()) { it.id }
                    blocks.filter { it.parent !in ids }.map { JournalItem(it) }
                }
                "block" -> journalTree(blocks, collapsed.toSet(), rootId = id)
                else -> blocks.take(limit).map { JournalItem(it) }
            }
        }
        fun toggle(id: String) {
            collapsed = ArrayList(if (id in collapsed) collapsed - id else collapsed + id)
        }
        if (!loading && error == null) {
            val edges = remember(data, limit, chatLimit, rawLimit) {
                buildMap<String, String> {
                    if (type in listOf("search","page") && blocks.size > limit)
                        for (i in limit - 4 until limit) put(blocks[i].id, "block")
                    if (type == "search" && data.messages.size > chatLimit)
                        for (i in chatLimit - 4 until chatLimit) put("message/" + data.messages[i].id, "chat")
                    if (type in listOf("search","raw") && data.raw.size > rawLimit)
                        for (i in rawLimit - 4 until rawLimit) put("raw/" + data.raw[i].id, "raw")
                }
            }
            if (edges.isNotEmpty()) LaunchedEffect(state, edges) {
                val section = snapshotFlow {
                    state.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { edges[it.key] }
                }.first { it != null }
                when (section) {
                    "block" -> limit += 80
                    "chat" -> chatLimit += 80
                    "raw" -> rawLimit += 80
                }
            }
        }
        if (type == "search" || type == "raw") {
            val dragging by state.interactionSource.collectIsDraggedAsState()
            val focus = LocalFocusManager.current
            LaunchedEffect(dragging) { if (dragging) focus.clearFocus() }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val notices = remember { SnackbarHostState() }
            LaunchedEffect(error) {
                val message = error ?: return@LaunchedEffect
                if (notices.showSnackbar(appText(message), appText(R.string.retry_action),
                        duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                    error = null
                    retry++
                }
            }
            CompositionLocalProvider(LocalSearchQuery provides query) {
            LazyColumn(Modifier.fillMaxSize(),state=state,contentPadding=PaddingValues(bottom=8.dp),
                verticalArrangement = if (when (type) {
                    "pages" -> data.pages.isEmpty()
                    "page" -> page == null
                    "search" -> emptySearch
                    "journal" -> blocks.isEmpty() && data.summary == null
                    "raw", "sources" -> data.raw.isEmpty()
                    "message" -> data.messages.isEmpty()
                    "block" -> current == null
                    else -> false
                }) Arrangement.Center else Arrangement.Top) {
                when (type) {
                    "journal" -> {
                        if (data.markdown != null) item {
                            Surface({ go("summary") },Modifier.fillMaxWidth(),shape=AppShapes.container,
                                color=MaterialTheme.colorScheme.surfaceContainerLow) {
                                Column(Modifier.background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.primaryContainer,
                                    MaterialTheme.colorScheme.surfaceContainerLow))).padding(horizontal=16.dp,vertical=10.dp),
                                    verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.primary) {
                                        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                            Icon(painterResource(R.drawable.ic_ai),null,Modifier.size(17.dp))
                                            Text(appText(R.string.memory_daily_summary),Modifier.weight(1f),style=MaterialTheme.typography.labelMedium,
                                                fontSize=12.sp,lineHeight=16.sp)
                                            Icon(painterResource(R.drawable.ic_chevron),null,Modifier.size(17.dp))
                                        }
                                    }
                                    SummaryMarkdown(data.markdown, preview = true)
                                }
                            }
                        }
                        if (blocks.isEmpty() && data.summary == null) item {
                            AppEmptyState(appText(R.string.j_noentries), R.drawable.ic_notebook_text)
                        }
                    }
                    "summary" -> item {
                        JournalMeta(formatSummaryDate(day.date), Modifier.padding(bottom = 8.dp))
                        data.markdown?.let { SummaryMarkdown(it, preview = false) }
                        if (visible.isNotEmpty()) Caption(appText(R.string.j_related))
                    }
                    "pages","search" -> {
                        if (type == "search" && query.isBlank()) {
                            item { AppEmptyState(appText(R.string.j_search_empty), R.drawable.ic_search) }
                        } else {
                            if (type=="pages" && matches.isNotEmpty()) item { Caption(appText(R.string.j_recent)) }
                            if (type=="pages" && matches.isEmpty()) item { AppEmptyState(appText(R.string.j_empty), R.drawable.ic_files) }
                            if (matches.isNotEmpty() && type=="search") item { Caption(appText(R.string.j_pages)) }
                            items(matches,key={ it.id }) { p ->
                                val alias = p.aliases.firstOrNull { term.isNotEmpty() && it.contains(term, true) }
                                ContentRow(p.name, summary = alias?.let { appText(R.string.j_page_aliases, it) } ?: p.description,
                                    footer = appText(R.string.j_count, p.count)) { go("page/" + p.id) }
                            }
                            if (blocks.isNotEmpty()) item { Caption(appText(R.string.j_journal)) }
                            if (type == "search" && emptySearch)
                                item { AppEmptyState(appText(R.string.no_results), R.drawable.ic_search) }
                        }
                    }
                    "page" -> if (page!=null) item {
                        Text(page.name, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.headlineLarge)
                        if (page.aliases.isNotEmpty()) {
                            val separator = if (AppLanguage.locale().language == "zh") "、" else ", "
                            Text(appText(R.string.j_page_aliases, page.aliases.joinToString(separator)),
                                Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (page.description.isNotBlank()) Text(page.description,Modifier.padding(vertical=8.dp),style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        Caption(appText(R.string.j_count, page.count))
                    } else item { AppEmptyState(appText(R.string.j_empty_page), R.drawable.ic_files) }
                    "block" -> if (current!=null) item {
                        current.parent?.let { parent ->
                            AppPill(appText(R.string.j_parent)) { go("block/$parent") }
                        }
                        JournalRow(JournalItem(current, children = blocks.count { it.parent == id }), data.pages, go,
                            detail = true, collapsed = current.id in collapsed, onToggle = { toggle(current.id) })
                    }
                }
                if(type=="block" && current!=null) {
                    items(visible, key = { it.block.id }) { child ->
                        JournalRow(child, data.pages, go, collapsed = child.block.id in collapsed,
                            onToggle = { toggle(child.block.id) })
                    }
                    item {
                        PagePills(current,data.pages,go)
                        for ((label,links) in listOf(R.string.j_refs to data.outgoing,R.string.j_backlinks to data.incoming)) {
                            if (links.isNotEmpty()) Caption(appText(label))
                            links.forEach { (key,name) ->
                                ContentRow(name.displayJournalText()) { go("block/$key") }
                            }
                        }
                        if (data.raw.isNotEmpty()) ContentRow(appText(R.string.j_raw),
                            summary = data.raw.first().text, footer = appText(R.string.j_transcript_count, data.raw.size)) {
                            go("sources/" + current.id)
                        }
                    }
                }
                if (type == "raw" && data.raw.isEmpty())
                    item { AppEmptyState(appText(if (query.isBlank()) R.string.j_no_raw else R.string.no_results), R.drawable.ic_text_quote) }
                if ((type == "message" && data.messages.isEmpty()) || (type == "sources" && data.raw.isEmpty()) || (type == "block" && current == null))
                    item { AppEmptyState(appText(R.string.no_results)) }
                if (type != "block") items(visible, key = { it.block.id }) { entry ->
                    val block = entry.block
                    if(type=="summary" || type=="page" || type=="search") {
                        val detail = remember(block, query, data.pages) {
                            val fields = listOf(block.body.displayJournalText(), (block.value + " " + block.unit).trim())
                            if (term.isEmpty()) fields.firstOrNull { it.isNotEmpty() }.orEmpty()
                            else fields.firstOrNull { it.contains(term, true) }
                                ?: data.pages.asSequence().filter { it.id in block.pages }
                                    .flatMap { listOf(it.name) + it.aliases }.firstOrNull { it.contains(term, true) }
                                ?: fields.first()
                        }
                        ContentRow(block.title.displayJournalText(),
                            time = if (type == "summary") formatClock(block.at) else formatDayTime(block.at, dot = true),
                            summary = detail) { go("block/" + block.id) }
                    } else {
                        JournalRow(entry, data.pages, go, collapsed = block.id in collapsed,
                            onToggle = { toggle(block.id) })
                    }
                }
                if (type == "search" && data.messages.isNotEmpty()) {
                    item { Caption(appText(R.string.j_chat)) }
                    items(data.messages.take(chatLimit), key = { "message/" + it.id }) { message ->
                        val preview = remember(message, query) { previewText(message.text, query, markdown = !message.user) }
                        ContentRow(preview, time = formatDayTime(message.at, dot = true)) { go("message/" + message.id) }
                    }
                }
                if(type=="search" && data.raw.isNotEmpty()) item { Caption(appText(R.string.j_raw)) }
                if(type!="block") items(if (type=="sources") data.raw else data.raw.take(rawLimit), key = { "raw/" + it.id }) { segment ->
                    val links = data.origins[segment.id].orEmpty()
                    val singleLink = links.size == 1 && type != "sources"
                    val link = if (!singleLink) Modifier else Modifier.rowClick(label = appText(R.string.j_open_entry)) {
                        go("block/" + links.single().first)
                    }
                    Column(Modifier.fillMaxWidth().then(link).padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        val isSelf = segment.speakerIsSelf && segment.speaker.status == "matched"
                        val time = if (type == "raw" || type == "sources") formatClock(segment.startedAt) else formatDayTime(segment.startedAt)
                        val caption = if (isSelf) time + "  " + appText(R.string.speaker_me) else time
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            JournalMeta(if (type == "raw" && isLowInformationTranscript(segment.text))
                                caption + "  ·  " + appText(R.string.j_low_info_tag) else caption, Modifier.weight(1f))
                            if (singleLink) Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        AudioTaggedTranscript(com.locusable.admh.ui.components.searchHighlight(segment.text),segment.audioTags.takeIf { showTags })
                        if (links.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            links.forEach { (key, name) ->
                                AppPill(name.displayJournalText()) { go("block/$key") }
                            }
                        }
                    }
                }
                if (type == "message") items(data.messages) { message ->
                    var open by rememberSaveable(message.id) { mutableStateOf(false) }
                    ChatMessage(message, data.markdown, open, detail = true) { open = !open }
                }
            }
            }
            SnackbarHost(notices, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
internal fun JournalHeader(title: Int, capture: (Boolean) -> Unit, go: (String) -> Unit) {
    val cap by AmbientRecorder.state.collectAsState()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 290.dp || maxWidth.value / LocalDensity.current.fontScale < 245f
        SettingsPageTitle(appText(title), actions = {
            CaptureStatusPill(cap, capture, compact)
            IconButton({ go("search") }) { AppIcon(R.drawable.ic_search, appText(R.string.j_search)) }
            IconButton({ go("settings") }) { AppIcon(R.drawable.ic_settings, appText(R.string.settings)) }
        })
    }
}

@Composable
internal fun CaptureStatusPill(cap: CaptureState, capture: (Boolean) -> Unit, compact: Boolean = false) {
    val label = when (cap.phase) {
        CapturePhase.Off -> R.string.j_paused
        CapturePhase.Starting -> R.string.j_starting
        CapturePhase.Recording -> R.string.j_recording
        CapturePhase.Waiting -> R.string.j_waiting_mic
        CapturePhase.Stopping -> R.string.j_stopping
    }
    val busy = cap.phase == CapturePhase.Starting || cap.stopping
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    Surface(onClick = { capture(!cap.engaged) }, enabled = !busy,
        modifier = if (compact) Modifier.semantics { stateDescription = appText(label) } else Modifier,
        shape = RoundedCornerShape(24.dp),
        color = when {
            !cap.recording -> colors.surfaceContainerLow
            dark -> Color(0xFF20332E)
            else -> Color(0xFFEAF4EF)
        },
        contentColor = when {
            !cap.recording -> colors.onSurfaceVariant
            dark -> Color(0xFF96DBBF)
            else -> Color(0xFF20745D)
        }) {
        Row(Modifier.widthIn(max = 148.dp).heightIn(min = 32.dp).padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else Icon(painterResource(if (cap.engaged) R.drawable.ic_pause else R.drawable.ic_mic),
                appText(if (cap.engaged) R.string.j_stop_record else R.string.start_recording),
                Modifier.size(16.dp))
            if (!compact) Text(appText(label), style = MaterialTheme.typography.bodySmall, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SummaryMarkdown(markdown: PreparedMarkdown, preview: Boolean) {
    ConversationMessageText(markdown.content, fromUser = false, prepared = markdown,
        style = if (preview) MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp)
            else MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 21.sp),
        compact = preview, journalSummary = true, textColor = MaterialTheme.colorScheme.onSurface)
}
