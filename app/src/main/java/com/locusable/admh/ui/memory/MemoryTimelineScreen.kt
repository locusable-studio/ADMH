package com.locusable.admh.ui.memory

import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.isSingleCharacterMemory
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.domain.memory.MemoryTimelineEntry
import com.locusable.admh.data.memory.MemoryTopics

import com.locusable.admh.capture.*

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.settings.SettingsPageTitle
import com.locusable.admh.ui.settings.SettingsScaffold
import com.locusable.admh.ui.settings.SettingsBottomBack
import kotlinx.coroutines.CancellationException

@Composable
internal fun MemoryTimelineScreen(backTitle: String = appText(R.string.home), onBack: () -> Unit) {
    val context = LocalContext.current
    var today by remember { mutableStateOf(java.time.LocalDate.now()) }
    var zone by remember { mutableStateOf(java.time.ZoneId.systemDefault()) }
    var selectedDate by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(today.toString()) }
    val day = MemoryDay(java.time.LocalDate.parse(selectedDate), zone)
    LaunchedEffect(today,zone) {
        val next = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        kotlinx.coroutines.delay(maxOf(1L,next-System.currentTimeMillis()+100))
        val current = java.time.LocalDate.now(zone)
        if (selectedDate == today.toString()) selectedDate = current.toString()
        today = current
    }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                val current = java.time.LocalDate.now()
                if (selectedDate == today.toString()) selectedDate = current.toString()
                today = current
                zone = java.time.ZoneId.systemDefault()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val hideShort = rememberHideShortMemories()
    val revision by MemoryStore.changes.collectAsState()
    val topicRevision by MemoryTopics.changes.collectAsState()
    val summaryRevision by com.locusable.admh.data.memory.DailyMemoryStore.changes.collectAsState()
    var topicsOnly by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(true) }
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var memories by remember(query,day,topicsOnly) { mutableStateOf<List<MemoryTimelineEntry>>(emptyList()) }
    var requestedPages by remember(query,day,topicsOnly) { mutableIntStateOf(1) }
    var retry by remember { mutableIntStateOf(0) }
    var more by remember(query,day,topicsOnly) { mutableStateOf(false) }
    var error by remember(query,day,topicsOnly) { mutableStateOf(false) }
    var loadedRevision by remember(query,day,topicsOnly) { mutableStateOf<Pair<Long, Long>?>(null) }
    var requestGeneration by remember { mutableLongStateOf(0) }
    var loading by remember(query,day,topicsOnly) { mutableStateOf(true) }
    LaunchedEffect(query, day, topicsOnly, revision, topicRevision, requestedPages, retry) {
        val request = ++requestGeneration
        loading = true
        try {
            if (query.isNotBlank()) kotlinx.coroutines.delay(250)
            val keepThrough = if (query.isBlank()) memories.lastOrNull() else null
            val page = loadTimelinePages(requestedPages, 50, keepThrough,
                reached = { row, old -> row.startedAt < old.startedAt || (row.startedAt == old.startedAt && row.id <= old.id) },
                initialRows = if (loadedRevision == (revision to topicRevision)) memories else emptyList(),
                fetch = { offset, cursor ->
                    MemoryTopics.timeline(context, cursor?.startedAt ?: Long.MAX_VALUE, cursor?.id ?: "\uffff", day, topicsOnly, query.trim())
                })
            val newMemories = page.rows.distinctBy { it.id }
            memories = newMemories
            loadedRevision = revision to topicRevision
            more = page.hasMore
            error = false
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = true }
        finally { if (requestGeneration == request) loading = false }
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(day,query,topicsOnly) { listState.scrollToItem(0) }
    val visibleMemories = remember(memories, hideShort) {
        groupMemoryTimeline(memories.filter { entry ->
            entry.hasContent && (entry.memory?.let { com.locusable.admh.domain.text.hasTranscriptContent(it.text) } ?: true) &&
                (!hideShort || !entry.hiddenByShortFilter)
        })
    }
    com.locusable.admh.ui.components.AutoPagination(listState,
        enabled = more && !loading && !error, pageKey = listOf(day, query, topicsOnly, memories.lastOrNull()?.id)) {
        loading = true
        requestedPages = maxOf(requestedPages, (memories.size + 49) / 50) + 1
    }
    MaterialTheme {


    SettingsScaffold(bottomBar = { SettingsBottomBack(backTitle, onBack) }) { padding ->
        com.locusable.admh.ui.components.AppCollectionList(listState, padding, header = {
            SettingsPageTitle(appText(R.string.all_day_memory), actions = { MemoryViewSwitch(topicsOnly) { topicsOnly = it } })
            MemoryDaySelector(day.date, today, Triple(revision, summaryRevision, zone),
                query = query, onQueryChange = { query = it.take(300) },
                loadMarkers = { month -> com.locusable.admh.data.memory.MemoryCalendarStore.month(context, month, zone, true) }
            ) { selectedDate = it.toString() }
        }) {
            if (topicsOnly && query.isBlank() && visibleMemories.isEmpty()) item(key = "daily-summary") { DailyMemoryCard(day) }
            if (error) item { com.locusable.admh.ui.components.AppErrorState(appText(R.string.read_failed)) { retry++ } }
            if (!loading && !error && !more && visibleMemories.isEmpty()) item { com.locusable.admh.ui.components.AppEmptyState(appText(if (query.isNotBlank() || memories.isNotEmpty()) R.string.no_results else if (topicsOnly) R.string.memory_topics_empty else R.string.collection_empty)) }
            itemsIndexed(visibleMemories, key = { _, entry -> "$selectedDate-${entry.id}" }) { index, entry ->
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (topicsOnly && index == 0 && query.isBlank()) DailyMemoryCard(day)
                val topic = entry.topic
                if (topic != null) CompositionLocalProvider(com.locusable.admh.ui.components.LocalSearchQuery provides query) { MemoryTopicCard(topic, hideShort, day) }
                else {
                    Card(Modifier.fillMaxWidth(), shape = com.locusable.admh.ui.components.AppShapes.container,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Box(Modifier.padding(com.locusable.admh.ui.components.CollectionCardPadding)) { CompositionLocalProvider(com.locusable.admh.ui.components.LocalSearchQuery provides query) { MemoryTranscriptContent(checkNotNull(entry.memory), parts = entry.transcriptParts) } }
                    }
                }
            }
            }
            if (loading || more) item(key = "pagination") {
                Box(Modifier.fillMaxWidth().height(32.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                    if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }
        }
    }
    }
}
