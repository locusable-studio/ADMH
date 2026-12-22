package com.locusable.admh.ui.memory

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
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
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.components.*
import com.locusable.admh.ui.settings.*
import java.time.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.locusable.admh.application.memory.MemoryProcessingWorker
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
    var locateTask by rememberSaveable { mutableStateOf<String?>(null) }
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
    val openedStack = stack
    val back: () -> Unit = back@{
        if (stack !== openedStack) return@back
        focus.clearFocus()
        if (stack.isNotEmpty()) {
            holder.removeState(stateKey)
            tabSnapshots.remove(stateKey)
            stack = ArrayList(stack.dropLast(1))
        } else root = 0
    }
    val go: (String) -> Unit = go@{ next ->
        if (stack !== openedStack || next == route) return@go
        focus.clearFocus()
        val previous = stack.getOrNull(stack.lastIndex - 1)
        if (next == previous || next.startsWith("block/") && !next.contains('?') && next == previous?.substringBefore('?')) {
            back()
        } else if (next.startsWith("date/")) {
            date = next.substringAfter('/')
        } else if (next.startsWith("locate/")) {
            val (_, at, id) = next.split('/', limit = 3)
            date = Instant.ofEpochMilli(at.toLong()).atZone(zone).toLocalDate().toString()
            stack.forEachIndexed { i, item -> holder.removeState("level:${i + 1}:$item") }
            tabSnapshots.keys.removeAll { it.startsWith("level:") }
            stack = arrayListOf()
            root = 0
            locateTask = id
        } else stack = ArrayList(stack + next)
    }
    BackHandler(stack.isNotEmpty() || root != 0, onBack=back)
    val recorder by AmbientRecorder.state.collectAsState()
    val notices = remember { SnackbarHostState() }
    LaunchedEffect(recorder.error) {
        if (recorder.error.isNotBlank()) notices.showSnackbar(recorder.error)
    }
    val showTabs = stack.isEmpty() && !WindowInsets.isImeVisible
    var barHeight by remember { mutableIntStateOf(0) }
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
                            { chat.clear(context) }, chat::onAutomationEnabled)
                    } else if (route == "chat") JournalChat(chat,padding,go,chatReselected,capture)
                    else if (route == "categories") JournalCategoriesScreen(today,zone,padding,go)
                    else {
                        val displayedDay = if (route.startsWith("summary/"))
                            MemoryDay(LocalDate.parse(route.substringAfter('/')), zone) else day
                        JournalScreen(route,stateKey,displayedDay,today,padding,capture,go,listReselected,tabSnapshots,locateTask) {
                            locateTask = null
                        }
                    }
                }
                SnackbarHost(notices, Modifier.align(Alignment.BottomCenter))
            }
            if (showTabs) {
                val palette = MaterialTheme.colorScheme
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val width = with(LocalDensity.current) { (maxWidth / tabs.size - 16.dp).roundToPx() }
                    val style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, lineHeight = 18.sp)
                    val measurer = rememberTextMeasurer()
                    val compactRaw = measurer.measure(appText(R.string.j_raw),style,softWrap=false).size.width > width
                    val labels = tabs.map { (title, _) ->
                        appText(if (compactRaw && title == R.string.j_raw) R.string.j_raw_short else title)
                    }
                    val navStyle = (24 downTo 18).firstNotNullOfOrNull { halfSp ->
                        style.copy(fontSize = (halfSp / 2f).sp).takeIf { candidate ->
                            labels.all { measurer.measure(it,candidate,softWrap=false).size.width < width }
                        }
                    } ?: style.copy(fontSize = 9.sp)
                    NavigationBar(Modifier.onSizeChanged { barHeight = it.height }, containerColor = palette.surfaceContainerLow) {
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
                                label = {
                                    val compact = title == R.string.j_raw && compactRaw
                                    Text(labels[index],
                                        modifier = Modifier.fillMaxWidth().then(if (compact)
                                            Modifier.semantics { contentDescription = appText(title) } else Modifier),
                                        style = navStyle, fontWeight = if (root == index) androidx.compose.ui.text.font.FontWeight.SemiBold
                                            else androidx.compose.ui.text.font.FontWeight.Medium,
                                        maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = palette.primary,
                                    selectedTextColor = palette.primary,
                                    indicatorColor = palette.primaryContainer,
                                ),
                            )
                        }
                    }
                }
            } else if (stack.isEmpty()) {
                // The keyboard replaces the tab bar instead of pushing the composer down first.
                Spacer(Modifier.windowInsetsBottomHeight(WindowInsets(bottom = barHeight)))
            }
        }
    }
}

private data class TabSnapshot(
    val day: MemoryDay?, val showLowInfo: Boolean,
    val revision: Long, val rawRevision: Long?, val data: Snapshot,
)

private data class Snapshot(
    val pages: List<JournalPage>, val blocks: List<JournalBlock>, val selected: JournalBlock?,
    val raw: List<MemorySegment>, val messages: List<JournalMessage>, val summary: DailySummary?,
    val related: List<LinkedEntry>,
    val origins: Map<String, TranscriptLinks>,
    val linkCounts: Map<String, JournalLinkCounts>,
    val parentTitle: String? = null,
    val sourceCounts: Map<String, Int> = emptyMap(),
    val openTaskCount: Int? = null,
    val term: String = "",
    val factMatches: Map<String,String> = emptyMap(),
    val summaryStart: Long? = null,
    val summaryCutoff: Long? = null,
    val categories: List<JournalCategory> = emptyList(),
    val categoryLinks: Map<String, Map<String,String>> = emptyMap(),
    val history: List<JournalBlock> = emptyList(),
    val activeCategory: JournalCategory? = null,
    val archived: Boolean = false,
    val refreshPending: Boolean = false,
    val markdown: PreparedMarkdown? = null,
    val pagesById: Map<String, JournalPage> = emptyMap(),
) {
    fun categoriesFor(id: String): List<JournalCategory> {
        val links = categoryLinks[id] ?: return emptyList()
        return categories.filter { it.id in links && links[it.id] != "excluded" }
    }

    fun categoryTitle(): String? = activeCategory?.name ?: if (selected?.kind == "todo") appText(R.string.j_todo) else null
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun JournalScreen(route: String, stateKey: String, day: MemoryDay, today: LocalDate, padding: PaddingValues, capture: (Boolean) -> Unit,
    go: (String) -> Unit, listReselected: Flow<Unit>, tabSnapshots: MutableMap<String, TabSnapshot>,
    locateTask: String?, onLocated: () -> Unit) {
    val context = LocalContext.current
    val type = route.substringBefore('/')
    val target = route.substringAfter('/',"")
    val id = if (type == "block") target.substringBefore('?') else target
    val search = if (type == "search") rememberSaveable { mutableStateOf(id) } else null
    val requested = search?.value.orEmpty().trim()
    val timeline = type == "journal" || type == "raw"
    val scopeDay = day.takeIf { timeline || type == "summary" }
    val showLowInfo = !rememberFilterLowInformation()
    val rawIncludesLowInfo = type == "raw" && showLowInfo
    var limit by rememberSaveable(scopeDay?.start,requested) { mutableIntStateOf(80) }
    var rawLimit by rememberSaveable(scopeDay?.start,requested,rawIncludesLowInfo) { mutableIntStateOf(80) }
    var chatLimit by rememberSaveable(requested) { mutableIntStateOf(80) }
    val revision by JournalStore.changes.collectAsState()
    val rawRevision = when (type) {
        "raw","sources","search" -> MemoryStore.changes.collectAsState().value
        else -> null
    }
    var snapshot by remember(scopeDay,route,rawIncludesLowInfo) {
        mutableStateOf(tabSnapshots[stateKey]?.takeIf {
            it.day == scopeDay && it.showLowInfo == rawIncludesLowInfo && it.data.term == requested &&
                it.revision == revision && it.rawRevision == rawRevision
        }?.data)
    }
    // Keep the list, highlighting and scroll position on the same completed search.
    val query = snapshot?.term ?: requested
    val state = key(route, scopeDay?.start, query, rawIncludesLowInfo) {
        if (type == "journal") {
            val window = remember { LazyLayoutCacheWindow(aheadFraction = 0.5f, behindFraction = 1f) }
            rememberLazyListState(cacheWindow = window)
        } else rememberLazyListState()
    }
    var followHead by remember(state) { mutableStateOf(false) }
    var collapsed by rememberSaveable(route, scopeDay?.start) { mutableStateOf(arrayListOf<String>()) }
    var error by remember(scopeDay,route,requested,rawIncludesLowInfo) { mutableStateOf<Int?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(route,scopeDay,revision,rawRevision,requested,limit,rawLimit,chatLimit,retry,rawIncludesLowInfo) {
        loading = true
        try {
            if (requested.isNotEmpty() && requested != query) delay(160)
            val q = requested
            val rows = SessionStore.readSnapshot(context) { db ->
                val pages = JournalStore.pages(db)
                val selected = if (type == "block")
                    JournalStore.blocks(db,id=id).firstOrNull() else null
                val parentTitle = selected?.parent?.let { parent ->
                    JournalStore.blocks(db, id = parent).firstOrNull()?.let { entry ->
                        entry.title.journalDisplay(pages.filter { it.id in entry.pages }).text
                    }
                }
                val saved = if (type == "journal" || type == "summary") JournalStore.visibleSummary(db,day) else null
                val blocks = when (type) {
                    "journal" -> JournalStore.blocks(db,day.start,day.end,ascending=true,limit=Int.MAX_VALUE)
                    "summary" -> if (saved == null) emptyList() else JournalStore.blocks(db,saved.start,saved.cutoff,
                        ascending=true,limit=Int.MAX_VALUE)
                    "block" -> JournalStore.blocks(db,descendantOf=id,ascending=true,limit=Int.MAX_VALUE)
                    "page" -> JournalStore.blocks(db,page=id,limit=limit+1)
                    "search" -> if (q.isBlank()) emptyList() else JournalStore.blocks(db,query=q,limit=limit+1)
                    else -> emptyList()
                }
                val raw = when (type) {
                    "sources" -> JournalStore.sources(db,id).asReversed()
                    "raw" -> MemoryStore.transcripts(db,day.start,day.end,rawLimit+1,showLowInfo)
                    "search" -> if (q.isBlank()) emptyList() else
                        MemoryStore.searchTranscripts(db,q,rawLimit+1)
                    else -> emptyList()
                }
                val messages = if (type=="message") JournalStore.messages(db,id=id.toLong()) else if (type=="search" && q.isNotBlank()) JournalStore.messages(db,q,chatLimit+1) else emptyList()
                val summary = saved?.let { record ->
                    val included = if (type == "journal" && record.start != day.start)
                        JournalStore.blocks(db,record.start,record.cutoff,limit=Int.MAX_VALUE) else blocks
                    val linked = included.asSequence().filter { it.at < record.cutoff }.flatMap { it.pages }.toSet()
                    DailySummary.parse(record.content.summaryDisplay(pages.filter { it.id in linked }))
                }
                val showCategories = type == "journal" || type == "block"
                val categoryLinks = if (showCategories)
                    JournalCategories.links(db,blocks.map { it.id }+listOfNotNull(selected?.id)) else emptyMap()
                val categories = if (showCategories) JournalCategories.list(db) else emptyList()
                val linked = categories.filter { category ->
                    categoryLinks[id]?.get(category.id)?.let { it != "excluded" } == true
                }
                val preferred = target.substringAfter("?category=", "")
                val active = linked.firstOrNull { it.id == preferred }
                    ?: linked.firstOrNull()?.takeUnless { selected?.kind == "todo" }
                val history = if (selected != null && active != null)
                    JournalStore.blocks(db,category=active.id,historyOf=selected,limit=limit+1) else emptyList()
                val related = if (selected == null) emptyList() else JournalStore.linkedEntries(db,id)
                val linkCounts = if (type == "journal" || type == "block") JournalStore.linkCounts(db, blocks) else emptyMap()
                val origins = JournalStore.transcriptLinks(db, raw.map { it.id }, pages, id.takeIf { type == "sources" })
                Snapshot(pages,blocks,selected,raw,messages,summary,related,origins,linkCounts,parentTitle,
                    archived = saved?.archived == true, refreshPending = saved?.pending == true,
                    summaryStart = saved?.start, summaryCutoff = saved?.cutoff,
                    term = q, factMatches = JournalFacts.matches(db,blocks,q),
                    sourceCounts = JournalStore.sourceCounts(db, (history + listOfNotNull(selected)).distinctBy { it.id }),
                    openTaskCount = if (type == "journal") JournalStore.openTaskCount(db) else null,
                    categories = categories, activeCategory = active, categoryLinks = categoryLinks, history = history)
            }
            val content = when (type) {
                "summary" -> rows.summary?.markdown()
                "message" -> rows.messages.firstOrNull()?.takeUnless { it.user }?.text
                else -> null
            }
            val ready = rows.copy(
                markdown = content?.let { PreparedMarkdown.prepare(it, snapshot?.markdown) },
                pagesById = if (rows.blocks.isEmpty() && rows.history.isEmpty()) emptyMap() else withContext(Dispatchers.Default) {
                    rows.pages.associateBy { it.id }
                },
            )
            if (timeline) {
                val previous = tabSnapshots[stateKey]?.takeIf {
                    it.day == day && (type != "raw" || it.showLowInfo == showLowInfo)
                }?.data
                val index = state.firstVisibleItemIndex
                val offset = state.firstVisibleItemScrollOffset
                if (previous != null && !state.isScrollInProgress) {
                    if (index == 0 && offset == 0) {
                        if (previous.raw.firstOrNull()?.id != ready.raw.firstOrNull()?.id ||
                            previous.blocks != ready.blocks || previous.summary != ready.summary) {
                            followHead = true
                        }
                    } else if (type == "raw") {
                        val anchor = previous.raw.getOrNull(index)
                        if (anchor != null && ready.raw.getOrNull(index)?.id != anchor.id) {
                            val next = ready.raw.indexOfFirst { it.id == anchor.id }
                            if (ready.raw.size > rawLimit && (next == rawLimit ||
                                    next < 0 && ready.raw.last().startedAt >= anchor.startedAt)) {
                                rawLimit += 80
                                return@LaunchedEffect
                            }
                            // While mounted, LazyColumn already keeps the visible key when new transcripts arrive.
                            if (snapshot == null && next >= 0) state.requestScrollToItem(next, offset)
                        }
                    } else if (snapshot == null) {
                        // On tab re-entry LazyListState restores an index, not the previously visible key.
                        val folded = collapsed.toSet()
                        val oldIndex = index - if (previous.summary == null) 0 else 1
                        val anchor = journalTree(previous.blocks, folded).getOrNull(oldIndex)?.block?.id
                        val row = journalTree(ready.blocks, folded).indexOfFirst { it.block.id == anchor }
                        if (row >= 0) state.requestScrollToItem(row + if (ready.summary == null) 0 else 1, offset)
                    }
                }
            }
            tabSnapshots[stateKey] = TabSnapshot(scopeDay, rawIncludesLowInfo, revision, rawRevision, ready)
            snapshot = ready
            error = null
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            if (requested != query) snapshot = null
            error = R.string.j_failed
        }
        finally { loading = false }
    }
    if (followHead) LaunchedEffect(state) {
        followHead = false
        state.scrollToItem(0)
    }
    val data = snapshot
    val page = data?.pages?.find { it.id==id }
    val title = when(type) {
        "message" -> R.string.j_message
        "journal" -> R.string.j_journal
        "block" -> R.string.j_detail
        "pages","page" -> R.string.j_pages
        "raw","sources" -> R.string.j_raw
        "summary" -> R.string.memory_daily_summary
        else -> R.string.j_search
    }
    Column(Modifier.fillMaxSize().padding(padding)) {
        when (type) {
            "journal", "pages", "raw" -> JournalHeader(title, capture, go)
            "block" -> {
                val heading = if (data == null && loading) ""
                    else data?.categoryTitle() ?: appText(title)
                val count = data?.takeUnless { it.history.take(limit).any { row -> row.id == id } }?.sourceCounts?.get(id) ?: 0
                SettingsPageTitle(heading, secondary = true, actions = if (count > 0) ({
                    JournalSourcesAction(count) { go("sources/$id") }
                }) else null)
            }
            "page", "summary" -> SettingsPageTitle(appText(title), secondary = true)
            else -> SettingsPageTitle(appText(title))
        }
        if (search != null) {
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (LocalCompactIme.current) {
                    IconButton(checkNotNull(LocalPageBack.current)) { AppIcon(R.drawable.ic_back, appText(R.string.back)) }
                }
                JournalSearchField(search.value, appText(R.string.j_search_hint), Modifier.weight(1f)) {
                    search.value = it
                }
            }
        }
        JournalProgress(loading && data == null)
        if (timeline) {
            JournalDateSelector(day, today, revision, showLowInfo,
                trailing = if (type == "journal") ({
                    CategoriesButton(data?.openTaskCount) { go("categories") }
                }) else null) { go("date/$it") }
        }
        LaunchedEffect(listReselected, state) {
            listReselected.collect { state.requestScrollToItem(0) }
        }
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
        val historyRows = remember(data.history,limit) { data.history.take(limit) }
        val inHistory = remember(historyRows) { historyRows.mapTo(hashSetOf()) { it.id } }
        val relatedIds = remember(data.related) { data.related.mapTo(hashSetOf()) { it.id } }
        var located by rememberSaveable(route) { mutableStateOf(false) }
        if ((!located || id !in inHistory) && data.history.isNotEmpty() && !loading && error == null) {
            LaunchedEffect(data.history,limit) {
                val index = historyRows.indexOfFirst { it.id == id }
                if (index < 0 && data.history.size > limit) {
                    limit *= 2
                } else {
                    if (!located && index > 0) state.requestScrollToItem(index + 2)
                    located = true
                }
            }
        }
        val pagesById = data.pagesById
        val entities = if (data.raw.isEmpty()) null else remember(data.pages) { TranscriptEntities(data.pages) }
        val term = query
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
        if (type == "journal" && locateTask != null) LaunchedEffect(locateTask, visible) {
            val index = visible.indexOfFirst { it.block.id == locateTask }
            if (index >= 0) {
                state.requestScrollToItem(index + if (data.summary == null) 0 else 1)
            } else if (blocks.any { it.id == locateTask }) {
                val parents = blocks.associate { it.id to it.parent }
                val path = generateSequence(parents[locateTask]) { parents[it] }.take(parents.size).toSet()
                if (collapsed.any { it in path }) {
                    collapsed = ArrayList(collapsed - path)
                    return@LaunchedEffect
                }
            }
            onLocated()
        }
        if (!loading && error == null && requested == query) {
            val edges = remember(data, limit, chatLimit, rawLimit) {
                buildMap<String, String> {
                    if (type in listOf("search","page") && blocks.size > limit)
                        for (i in limit - 4 until limit) put(blocks[i].id, "block")
                    if (data.history.size > limit)
                        for (i in limit - 4 until limit) put("history/" + data.history[i].id, "block")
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
        if (search != null) {
            val dragging by state.interactionSource.collectIsDraggedAsState()
            val focus = LocalFocusManager.current
            LaunchedEffect(dragging) { if (dragging) focus.clearFocus() }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val jumpHeight = remember(state) { mutableIntStateOf(0) }
            val notices = remember { SnackbarHostState() }
            LaunchedEffect(error) {
                val message = error ?: return@LaunchedEffect
                if (notices.showSnackbar(appText(message), appText(R.string.retry_action),
                        duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                    error = null
                    retry++
                }
            }
            val toggleTask = rememberTaskToggle(notices) { retry++ }
            CompositionLocalProvider(LocalSearchQuery provides query, LocalTaskToggle provides toggleTask) {
            LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(bottom = 8.dp),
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
                        if (data.summary != null) item(key = "summary:${day.start}") {
                            JournalSummaryRow(data.summary, data.archived) { go("summary/${day.date}") }
                            if (blocks.isNotEmpty()) Spacer(Modifier.height(8.dp))
                        }
                        if (blocks.isEmpty() && data.summary == null) item {
                            AppEmptyState(appText(R.string.j_noentries), R.drawable.ic_notebook_text)
                        }
                    }
                    "summary" -> item {
                        JournalMeta(formatSummaryDate(day.date) + " · " + appText(R.string.j_summary_until, formatClock(data.summaryCutoff ?: day.summaryTime.toInstant().toEpochMilli(), day.zone)), Modifier.padding(bottom = 8.dp))
                        if (data.archived) {
                            JournalMeta(appText(R.string.j_snapshot_info))
                            val scope = rememberCoroutineScope()
                            val cutoff = data.summaryCutoff ?: day.summaryTime.toInstant().toEpochMilli()
                            if (data.refreshPending) JournalMeta(appText(R.string.j_snapshot_queued))
                            else if (blocks.any { it.at < cutoff }) TextButton(onClick = {
                                scope.launch {
                                    try {
                                        JournalStore.requestSummaryRefresh(context, day, data.summaryStart ?: day.start)
                                        MemoryProcessingWorker.recover(context)
                                    } catch (e: CancellationException) { throw e }
                                    catch (_: Exception) { error = R.string.j_failed }
                                }
                            }) { Text(appText(R.string.j_snapshot_refresh)) }
                        }
                        data.markdown?.let { SummaryMarkdown(it) } ?: AppEmptyState(appText(R.string.no_results))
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
                                PageRow(p.name, p.count, alias?.let { appText(R.string.j_page_aliases, it) } ?: p.description) {
                                    go("page/" + p.id)
                                }
                            }
                            if (blocks.isNotEmpty()) item { Caption(appText(R.string.j_journal)) }
                            if (type == "search" && emptySearch)
                                item { AppEmptyState(appText(R.string.no_results), R.drawable.ic_search) }
                        }
                    }
                    "page" -> if (page!=null) item {
                        Text(page.name, Modifier.padding(top = 8.dp).semantics { heading() },
                            style = MaterialTheme.typography.headlineSmall)
                        if (page.aliases.isNotEmpty()) {
                            val separator = if (AppLanguage.locale().language == "zh") "、" else ", "
                            Text(appText(R.string.j_page_aliases, page.aliases.joinToString(separator)),
                                Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (page.description.isNotBlank()) Text(page.description, Modifier.padding(top = 12.dp),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                        Caption(pluralStringResource(R.plurals.j_count, page.count, page.count))
                    } else item { AppEmptyState(appText(R.string.j_empty_page), R.drawable.ic_files) }
                }
                if(type=="block" && current!=null) {
                    val linkedPages = data.pages.filter { it.id in current.pages }
                    val inTimeline = id in inHistory
                    item(key = "entry/$id") {
                        JournalDetail(current, data.parentTitle, linkedPages, inTimeline, go)
                        FactHistory(current)
                        if (current.kind == "todo") TextButton(onClick = { go("locate/${current.at}/$id") }) {
                            Icon(painterResource(R.drawable.ic_calendar_days), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(appText(R.string.j_task_day))
                        }
                    }
                    if (data.history.isNotEmpty()) {
                        item(key = "timeline/$id") { Caption(appText(R.string.cat_timeline)) }
                        items(historyRows, key = { "history/" + it.id }) { entry ->
                            JournalHistoryRow(entry, today, day.zone, current = entry.id == id,
                                first = entry === historyRows.first(), last = entry === data.history.last(),
                                relation = if (entry.id !in relatedIds) null else when {
                                    entry.at < current.at -> R.string.j_refs
                                    entry.at > current.at -> R.string.j_backlinks
                                    else -> R.string.j_concurrent
                                },
                                sourceCount = data.sourceCounts[entry.id] ?: 0, openSources = { go("sources/" + entry.id) }) {
                                if (entry.id != id) {
                                    val preview = remember(entry, pagesById) { entry.preview(pagesById) }
                                    Text(preview.body.text.ifBlank { preview.title.text }, style = MaterialTheme.typography.bodyMedium)
                                } else if (current.body.isNotBlank()) {
                                    JournalEntryBody(current, linkedPages, go)
                                } else if (entry !== historyRows.first()) {
                                    Text(current.title.displayJournalText(), style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                    val topics = blocks.count { it.parent == id }
                    if (topics > 0) item(key = "topics/$id") {
                        JournalTopicsHeading(topics, current.id in collapsed) { toggle(current.id) }
                    }
                    items(visible, key = { it.block.id }) { child ->
                        JournalRow(child, pagesById, go, collapsed = child.block.id in collapsed,
                            categories = data.categoriesFor(child.block.id),
                            onToggle = { toggle(child.block.id) }, linkCounts = data.linkCounts[child.block.id])
                    }
                    if (linkedPages.isNotEmpty()) item(key = "links/$id") {
                        Caption(appText(R.string.j_links))
                        PagePills(linkedPages, go)
                    }
                    val (earlier, remaining) = data.related.filterNot { it.id in inHistory }.partition { it.at < current.at }
                    val (simultaneous, later) = remaining.partition { it.at == current.at }
                    for ((label, links) in listOf(R.string.j_refs to earlier, R.string.j_concurrent to simultaneous,
                        R.string.j_backlinks to later)) {
                        if (links.isNotEmpty()) item { Caption(appText(label)) }
                        items(links, key = { "ref/${it.id}" }) { entry ->
                            val date = Instant.ofEpochMilli(entry.at).atZone(day.zone).toLocalDate()
                            JournalReference(entry.title, formatSelectedDay(date, today),
                                formatClock(entry.at, day.zone)) { go("block/${entry.id}") }
                        }
                    }
                }
                if (type == "raw" && data.raw.isEmpty())
                    item { AppEmptyState(appText(R.string.j_no_raw), R.drawable.ic_text_quote) }
                if ((type == "message" && data.messages.isEmpty()) || (type == "sources" && data.raw.isEmpty()) || (type == "block" && current == null))
                    item { AppEmptyState(appText(R.string.no_results)) }
                if (type != "block") items(visible, key = { it.block.id },
                    contentType = { if (type == "journal") it.depth == 0 else null }) { entry ->
                    val block = entry.block
                    if(type=="summary" || type=="page" || type=="search") {
                        val preview = remember(block, pagesById) { block.preview(pagesById) }
                        ContentRow(preview.title.text,
                            time = if (type == "summary") formatClock(block.at) else formatDayTime(block.at, dot = true),
                            summary = preview.excerpt(term, data.factMatches[block.id]), subtopic = block.parent != null) { go("block/" + block.id) }
                    } else {
                        JournalRow(entry, pagesById, go, collapsed = block.id in collapsed,
                            categories = data.categoriesFor(block.id),
                            onToggle = { toggle(block.id) },
                            linkCounts = data.linkCounts[block.id],
                            belowCalendar = entry == visible.first())
                        if (entry === visible.last()) JumpClearance(jumpHeight)
                    }
                }
                if (type == "search" && data.messages.isNotEmpty()) {
                    item { Caption(appText(R.string.j_chat)) }
                    items(data.messages.take(chatLimit), key = { "message/" + it.id }) { message ->
                        val preview = remember(message, query) { previewText(message.text, query, markdown = !message.user) }
                        MessageResult(preview, message.user, formatDayTime(message.at, dot = true)) { go("message/" + message.id) }
                    }
                }
                if(type=="search" && data.raw.isNotEmpty()) item { Caption(appText(R.string.j_raw)) }
                val transcripts = if (type == "sources") data.raw else data.raw.take(rawLimit)
                if (type != "block") items(transcripts,
                    key = { "raw/" + it.id }) { segment ->
                    val origin = data.origins[segment.id]
                    val display = remember(entities, segment.text, origin?.excludedPages) {
                        requireNotNull(entities).display(segment.text, origin?.excludedPages.orEmpty())
                    }
                    TranscriptRow(segment, origin?.entries.orEmpty(), showTags = showTags, display = display,
                        includeDate = type != "raw", markLowInfo = type == "raw" || type == "search",
                        sourceBlock = id.takeIf { type == "sources" }, go = go)
                    if (type == "raw" && segment === transcripts.last()) JumpClearance(jumpHeight)
                }
                if (type == "message") items(data.messages) { message ->
                    var open by rememberSaveable(message.id) { mutableStateOf(false) }
                    ChatMessage(message, data.markdown, open, detail = true) { open = !open }
                }
            }
            }
            if (timeline) key(route, day.start, rawIncludesLowInfo) {
                val raw = type == "raw"
                val first = if (raw) data.raw.firstOrNull()?.let { TimelineHead(it.id, it.startedAt) }
                    else visible.firstOrNull()?.block?.let { TimelineHead(it.id, it.at) }
                TimelineJump(state, first, data.summary != null, raw, error == null && notices.currentSnackbarData == null, jumpHeight,
                    Modifier.align(Alignment.BottomCenter)) { seen ->
                    if (raw) data.raw.any { it.id == seen } else blocks.any { it.id == seen }
                }
            }
            SnackbarHost(notices, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun JumpClearance(height: State<Int>) {
    if (height.value > 0) Spacer(Modifier.height(with(LocalDensity.current) { height.value.toDp() }))
}

@Composable
private fun JournalDateSelector(
    day: MemoryDay, today: LocalDate, revision: Long, showLowInfo: Boolean, trailing: (@Composable () -> Unit)?,
    onSelect: (LocalDate) -> Unit,
) {
    val context = LocalContext.current
    val rawRevision by MemoryStore.changes.collectAsState()
    MemoryDaySelector(day.date, today, Triple(revision, rawRevision, day.zone to showLowInfo),
        loadMarkers = { start, end ->
            SessionStore.read(context) { db -> JournalStore.markedDays(db, start, end, day.zone, showLowInfo) }
        }, trailing = trailing, onSelect = onSelect)
}

@Composable
internal fun JournalSearchField(query: String, hint: String, modifier: Modifier, onQuery: (String) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val input = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (query.isEmpty()) input.requestFocus() }
    AppTextField(query, { onQuery(it.take(300)) }, modifier.focusRequester(input),
        placeholder = { Text(hint, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
        singleLine = true,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { focus.clearFocus() }),
        trailingIcon = {
            if (query.isNotEmpty()) IconButton({ onQuery(""); input.requestFocus(); keyboard?.show() }) {
                AppIcon(R.drawable.ic_close, appText(R.string.j_close_search))
            } else AppIcon(R.drawable.ic_search)
        })
}

private val capturePillMaxWidth = 148.dp

@Composable
internal fun JournalHeader(title: Int, capture: (Boolean) -> Unit, go: (String) -> Unit) {
    val cap by AmbientRecorder.state.collectAsState()
    val heading = appText(title)
    val width = rememberTextMeasurer().measure(heading, MaterialTheme.typography.headlineSmall, softWrap = false).size.width
    val titleWidth = with(LocalDensity.current) { width.toDp() }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < titleWidth + 4.dp + capturePillMaxWidth + 48.dp * 2
        SettingsPageTitle(heading, actions = {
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
    Surface(onClick = { capture(!cap.engaged) }, enabled = !busy,
        modifier = if (compact) Modifier.semantics { stateDescription = appText(label) } else Modifier,
        shape = RoundedCornerShape(24.dp),
        color = if (cap.recording) Color(0xFFD51F32) else colors.surfaceContainerLow,
        contentColor = if (cap.recording) Color.White else colors.onSurfaceVariant) {
        Row(Modifier.widthIn(max = capturePillMaxWidth).heightIn(min = 32.dp).padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else Icon(painterResource(when {
                cap.phase == CapturePhase.Waiting -> R.drawable.ic_wait_for_mic
                cap.engaged -> R.drawable.ic_pause
                else -> R.drawable.ic_mic
            }),
                appText(if (cap.engaged) R.string.j_stop_record else R.string.start_recording),
                Modifier.size(16.dp))
            if (!compact) Text(appText(label), style = MaterialTheme.typography.bodySmall, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SummaryMarkdown(markdown: PreparedMarkdown) {
    ConversationMessageText(markdown.content, fromUser = false, prepared = markdown,
        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 22.sp),
        journalSummary = true, highlightVocabulary = true)
}
