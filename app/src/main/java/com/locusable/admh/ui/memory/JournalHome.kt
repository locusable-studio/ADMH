package com.locusable.admh.ui.memory

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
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
import com.locusable.admh.domain.memory.DailySummary
import com.locusable.admh.ui.assistant.ConversationMessageText
import androidx.compose.ui.unit.dp
import com.locusable.admh.AppLanguage
import com.locusable.admh.R
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.appText
import com.locusable.admh.capture.AmbientRecorder
import com.locusable.admh.capture.CapturePhase
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.components.*
import com.locusable.admh.ui.settings.*
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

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
        if (route.startsWith("sources/") && next == stack.dropLast(1).lastOrNull()) {
            back()
        } else if (next.startsWith("date/")) {
            date = next.substringAfter('/')
        } else stack = ArrayList(stack + next)
    }
    BackHandler(stack.isNotEmpty() || root != 0, onBack=back)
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
                    } else if (route == "chat") JournalChat(chat,padding,go)
                    else JournalScreen(route,day,today,padding,capture,go,back)
                }
            }
            if (showTabs) {
                val palette = MaterialTheme.colorScheme
                NavigationBar(containerColor = palette.surfaceContainerLow) {
                    tabs.forEachIndexed { index, (title, icon) ->
                        NavigationBarItem(
                            selected = root == index,
                            onClick = { focus.clearFocus(); root = index },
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

private data class Snapshot(
    val pages: List<JournalPage>, val blocks: List<JournalBlock>, val selected: JournalBlock?,
    val raw: List<MemorySegment>, val messages: List<JournalMessage>, val summary: String?,
    val outgoing: Map<String,String>, val incoming: Map<String,String>,
    val origins: Map<String,List<Pair<String,String>>>,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JournalScreen(route: String, day: MemoryDay, today: LocalDate, padding: PaddingValues, capture: (Boolean) -> Unit,
    go: (String) -> Unit, back: () -> Unit) {
    val context = LocalContext.current
    val type = route.substringBefore('/')
    val id = route.substringAfter('/',"")
    var query by rememberSaveable { mutableStateOf(if(type=="search") id else "") }
    var limit by rememberSaveable(route,day.date.toString(),query) { mutableIntStateOf(80) }
    var rawLimit by rememberSaveable(route,day.date.toString(),query) { mutableIntStateOf(80) }
    var chatLimit by rememberSaveable(route,query) { mutableIntStateOf(80) }
    val revision by JournalStore.changes.collectAsState()
    val rawRevision by MemoryStore.changes.collectAsState()
    var snapshot by remember(day,route,query) { mutableStateOf<Snapshot?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(route,day,revision,rawRevision,query,limit,rawLimit,chatLimit,retry) {
        if (query.isNotBlank()) delay(160)
        loading = true
        try {
            val q = query.trim()
            snapshot = SessionStore.readSnapshot(context) { db ->
                val pages = JournalStore.pages(db)
                val selected = if (type == "block")
                    JournalStore.blocks(db,id=id).firstOrNull() else null
                val blocks = when (type) {
                    "journal","summary" -> JournalStore.blocks(db,day.start,day.end,ascending=true,limit=Int.MAX_VALUE)
                    "block" -> JournalStore.blocks(db,parent=id,ascending=true,limit=limit+1)
                    "page" -> JournalStore.blocks(db,page=id,limit=limit+1)
                    "search" -> if (q.isBlank()) emptyList() else JournalStore.blocks(db,query=q,limit=limit+1)
                    else -> emptyList()
                }
                val raw = when (type) {
                    "block","sources" -> JournalStore.sources(db,id).asReversed()
                    "raw","search" -> if (type=="search" && q.isBlank()) emptyList() else {
                        val args = arrayOf((if (type=="raw") day.start else 0).toString(),
                            (if (type=="raw") day.end else Long.MAX_VALUE).toString(),q,(rawLimit+1).toString())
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
    var target by remember(route) { mutableStateOf<ActionTarget?>(null) }
    target?.let { selected ->
        JournalActions(selected, data?.pages.orEmpty()) { removed ->
            target = null
            if (removed && when (selected) {
                is ActionTarget.Entry -> type == "block" && selected.row.id == id
                is ActionTarget.Page -> type == "page" && selected.row.id == id
                is ActionTarget.Source -> type == "sources" && data?.raw?.size == 1
            }) back()
        }
    }
    val cap by AmbientRecorder.state.collectAsState()
    Column(Modifier.fillMaxSize().padding(padding)) {
        SettingsPageTitle(appText(title),actions={
            if (type == "block") data?.selected?.let { row -> MoreActions { target = ActionTarget.Entry(row) } }
            if (type == "page" && page != null) MoreActions { target = ActionTarget.Page(page) }
            if (type=="journal") {
                val label = when (cap.phase) {
                    CapturePhase.Off -> R.string.j_paused
                    CapturePhase.Starting -> R.string.j_starting
                    CapturePhase.Recording -> R.string.j_recording
                    CapturePhase.Waiting -> R.string.j_waiting_mic
                    CapturePhase.Stopping -> R.string.j_stopping
                }
                val busy = cap.phase == CapturePhase.Starting || cap.stopping
                Surface(onClick = { capture(!cap.engaged) }, enabled = !busy,
                    shape=RoundedCornerShape(24.dp),color=MaterialTheme.colorScheme.surfaceContainerLow,
                    contentColor = when {
                        !cap.recording -> MaterialTheme.colorScheme.onSurfaceVariant
                        MaterialTheme.colorScheme.surface.luminance() < 0.5f -> Color(0xFF92DDBF)
                        else -> Color(0xFF20745D)
                    }) {
                    Row(Modifier.heightIn(min=32.dp).padding(horizontal=12.dp, vertical=5.dp),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                        if (busy) CircularProgressIndicator(Modifier.size(16.dp),strokeWidth=2.dp)
                        else Icon(painterResource(if(cap.engaged) R.drawable.ic_pause else R.drawable.ic_mic),
                            appText(if(cap.engaged) R.string.j_stop_record else R.string.j_continue_record),Modifier.size(16.dp))
                        Text(appText(label),style=MaterialTheme.typography.bodySmall,maxLines=1)
                    }
                }
            }
            if (type=="journal" || type=="pages" || type=="raw") {
                IconButton({ go("search") }) { AppIcon(R.drawable.ic_search,appText(R.string.j_search)) }
                IconButton({ go("settings") }) { AppIcon(R.drawable.ic_settings,appText(R.string.settings)) }
            }
        })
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
                    } else AppIcon(R.drawable.ic_search)
                })
        }
        Box(Modifier.fillMaxWidth().height(4.dp)) {
            if (loading && data == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (type == "journal" && cap.error.isNotBlank()) {
            Text(cap.error, Modifier.padding(horizontal=20.dp), color=MaterialTheme.colorScheme.error,
                style=MaterialTheme.typography.bodySmall)
        }
        error?.let { message ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(appText(message), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
                TextButton({ error = null; retry++ }) { Text(appText(R.string.retry_action)) }
            }
        }
        if (type == "journal" || type == "raw") {
            MemoryDaySelector(day.date, today, Triple(revision,rawRevision,day.zone),
                loadMarkers = { month ->
                    SessionStore.read(context) { db ->
                        JournalStore.markedDays(db, month.atDay(1), month.plusMonths(1).atDay(1), day.zone)
                    }
                }) { go("date/$it") }
        }
        val state = key(route, day.date.toString(), query) { androidx.compose.foundation.lazy.rememberLazyListState() }
        var collapsed by rememberSaveable(day.date.toString()) { mutableStateOf(arrayListOf<String>()) }
        if (data == null) return@Column
        val showTags = com.locusable.admh.data.settings.rememberShowAudioTags()
        val blocks = data.blocks
        val current = data.selected
        val byParent = remember(blocks) { blocks.groupBy { it.parent } }
        val depths = remember(blocks) { mutableMapOf<String,Int>() }
        val roots=remember(blocks) {
            val ids=blocks.mapTo(hashSetOf()) { it.id }
            blocks.filter { it.parent !in ids }
        }
        val visible = remember(blocks,collapsed,limit) {
            if(type=="summary") roots else if (type!="journal") blocks.take(limit) else buildList {
                fun visit(row: JournalBlock, depth: Int) {
                    depths[row.id]=depth
                    add(row)
                    if (row.id !in collapsed) byParent[row.id]?.forEach { visit(it,depth+1) }
                }
                roots.asReversed().forEach { visit(it,0) }
            }
        }
        if (!loading && error == null) {
            val edges = remember(data, limit, chatLimit, rawLimit) {
                buildMap<String, String> {
                    if (type in listOf("search","page","block") && blocks.size > limit)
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
            CompositionLocalProvider(com.locusable.admh.ui.components.LocalSearchQuery provides query) {
            LazyColumn(Modifier.fillMaxSize(),state=state,contentPadding=PaddingValues(bottom=8.dp),
                verticalArrangement = if (type == "pages" && data.pages.isEmpty()) Arrangement.Center else Arrangement.Top) {
                when (type) {
                    "journal","raw" -> {
                        if (data.summary != null) item {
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
                                    SummaryMarkdown(data.summary, preview = true)
                                }
                            }
                        }
                        if (type=="journal" && blocks.isEmpty() && data.summary == null) item {
                            Box(Modifier.fillParentMaxHeight(0.58f), contentAlignment = Alignment.Center) {
                                AppEmptyState(appText(R.string.j_noentries), R.drawable.ic_notebook_text)
                            }
                        }
                    }
                    "summary" -> item {
                        Text(day.date.format(DateTimeFormatter.ofPattern(if(AppLanguage.locale().language=="zh") "M 月 d 日 · yyyy" else "MMM d · yyyy",AppLanguage.locale())),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        data.summary?.let { SummaryMarkdown(it, preview = false) }
                        Caption(appText(R.string.j_related))
                    }
                    "pages","search" -> {
                        val matches = data.pages.filter { it.name.contains(query.trim(),true) || it.description.contains(query.trim(),true) }
                        if (type=="pages" && matches.isNotEmpty()) item { Caption(appText(R.string.j_recent)) }
                        if (type=="pages" && matches.isEmpty()) item { AppEmptyState(appText(R.string.j_empty), R.drawable.ic_files) }
                        if (matches.isNotEmpty() && type=="search") item { Caption(appText(R.string.j_pages)) }
                        items(matches,key={ it.id }) { p ->
                            SettingsRow(p.name,appText(R.string.j_count,p.count),R.drawable.ic_note,
                                onLongClick = { target = ActionTarget.Page(p) }) { go("page/"+p.id) }
                        }
                        if (blocks.isNotEmpty()) item { Caption(appText(R.string.j_journal)) }
                        if (query.isNotBlank() && matches.isEmpty() && blocks.isEmpty() && data.messages.isEmpty() && data.raw.isEmpty())
                            item { AppEmptyState(appText(R.string.no_results)) }
                    }
                    "page" -> if (page!=null) item {
                        Text(page.name,Modifier.padding(top=8.dp),style=MaterialTheme.typography.headlineMedium)
                        if (page.description.isNotBlank()) Text(page.description,Modifier.padding(vertical=8.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        Caption(appText(R.string.j_count, page.count))
                    } else item { AppEmptyState(appText(R.string.j_empty_page), R.drawable.ic_files) }
                    "block" -> if (current!=null) item {
                        current.parent?.let { parent ->
                            TextButton({ go("block/$parent") }) { Text(appText(R.string.j_parent)) }
                        }
                        JournalRow(current,data.pages,go,true,0,null)
                    }
                }
                if(type=="block" && current!=null) {
                    items(visible,key={ it.id }) { child -> JournalRow(child,data.pages,go,false,1,null,
                        onLongClick = { target = ActionTarget.Entry(child) }) }
                    item {
                        PagePills(current,data.pages,go)
                        if (data.raw.isNotEmpty()) SettingsRow(appText(R.string.j_raw),data.raw.first().text.take(100),R.drawable.ic_text_quote) {
                            go("sources/"+current.id)
                        }
                        for ((label,links) in listOf(R.string.j_refs to data.outgoing,R.string.j_backlinks to data.incoming)) {
                            if (links.isNotEmpty()) Caption(appText(label))
                            links.forEach { (key,name) ->
                                TextButton({ go("block/$key") }, shape = AppShapes.control) { Text(name.displayJournalText()) }
                            }
                        }
                    }
                }
                if (type in listOf("raw","sources") && data.raw.isEmpty() || type=="block" && current==null)
                    item { AppEmptyState(appText(R.string.no_results)) }
                if(type!="block") items(visible, key = { it.id }) { block ->
                    val toggle: (() -> Unit)? = if (type=="journal" && byParent.containsKey(block.id)) ({
                        collapsed=ArrayList(if (block.id in collapsed) collapsed-block.id else collapsed+block.id)
                    }) else null
                    val depth=depths[block.id] ?: 0
                    if(type=="summary" || type=="page" || type=="search") {
                        SettingsRow(block.title.displayJournalText(),memoryTime(block.at,if(type=="summary") "HH:mm" else if(AppLanguage.locale().language=="zh") "M 月 d 日   HH:mm" else "MM-dd   HH:mm"),
                            when(type) { "page" -> R.drawable.ic_corner_down_right; "search" -> R.drawable.ic_notebook_text; else -> R.drawable.ic_clock_3 },
                            onLongClick = { target = ActionTarget.Entry(block) }) { go("block/"+block.id) }
                    } else {
                        JournalRow(block,data.pages,go,false,depth,toggle,
                            collapsed = block.id in collapsed || (depth == 0 && toggle == null),
                            timeline = type == "journal", onLongClick = { target = ActionTarget.Entry(block) })
                    }
                }
                if (type == "search" && data.messages.isNotEmpty()) {
                    item { Caption(appText(R.string.j_chat)) }
                    items(data.messages.take(chatLimit), key = { "message/" + it.id }) { message ->
                        SettingsRow(message.text, memoryTime(message.at, "MM-dd HH:mm"), R.drawable.ic_chat,
                            maxLines = 2) { go("message/" + message.id) }
                    }
                }
                if(type=="search" && data.raw.isNotEmpty()) item { Caption(appText(R.string.j_raw)) }
                if(type!="block") items(if (type=="sources") data.raw else data.raw.take(rawLimit), key = { "raw/" + it.id }) { segment ->
                    val links = data.origins[segment.id].orEmpty()
                    val actions = { target = ActionTarget.Source(segment) }
                    val linked = links.size == 1 && type != "sources"
                    val link = Modifier.rowClick(label = appText(if (linked) R.string.j_open_entry else R.string.j_more),
                        onLongClick = actions) {
                        if (linked) go("block/" + links.single().first) else actions()
                    }
                    Column(Modifier.fillMaxWidth().then(link).padding(bottom = 8.dp)) {
                        val isSelf = segment.speakerIsSelf && segment.speaker.status == "matched"
                        val time = memoryTime(segment.startedAt, if (type == "raw" || type == "sources") "HH:mm" else "MM-dd HH:mm")
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                Caption(if (isSelf) time + "  " + appText(R.string.speaker_me) else time)
                            }
                            MoreActions(actions)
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
                    Caption(memoryTime(message.at))
                    if (message.steps.isNotEmpty()) ExecutionDetails(message.steps, open) { open = !open }
                    com.locusable.admh.ui.assistant.ConversationMessageText(message.text, message.user, highlightVocabulary = true)
                }
            }
            }
        }
    }
}

@Composable
private fun SummaryMarkdown(text: String, preview: Boolean) {
    val markdown = remember(text, preview) {
        DailySummary.parse(text.displayJournalText()).markdown(preview)
    }
    ConversationMessageText(markdown, fromUser = false,
        style = if (preview) MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp)
            else MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 21.sp),
        compact = preview, journalSummary = true, textColor = MaterialTheme.colorScheme.onSurface)
}
