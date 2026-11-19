package com.locusable.admh.ui.memory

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
import com.locusable.admh.capture.*
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.memory.MemoryTopics
import com.locusable.admh.data.settings.rememberHideShortMemories
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.MemoryTimelineEntry
import com.locusable.admh.domain.memory.isSingleCharacterMemory
import com.locusable.admh.ui.settings.SettingsPageTitle
import com.locusable.admh.ui.settings.SettingsScaffold
import kotlinx.coroutines.CancellationException

@Composable
internal fun MemoryTimelineScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var today by remember { mutableStateOf(java.time.LocalDate.now()) }
    var zone by remember { mutableStateOf(java.time.ZoneId.systemDefault()) }
    var selectedDate by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(today.toString()) }
    val day = MemoryDay(java.time.LocalDate.parse(selectedDate), zone)
    var resumeRevision by remember { mutableIntStateOf(0) }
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
                resumeRevision++
                val current = java.time.LocalDate.now()
                if (selectedDate == today.toString()) selectedDate = current.toString()
                today = current
                zone = java.time.ZoneId.systemDefault()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    var selectedTopicId by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    var selectedDaily by androidx.compose.runtime.saveable.rememberSaveable(day) { mutableStateOf<String?>(null) }
    val hideShort = rememberHideShortMemories()
    val speakerRecognition = com.locusable.admh.ui.settings.rememberSpeakerRecognitionEnabled()
    val revision by MemoryStore.changes.collectAsState()
    val topicRevision by MemoryTopics.changes.collectAsState()
    val summaryRevision by com.locusable.admh.data.memory.DailyMemoryStore.changes.collectAsState()
    var topicsOnly by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(true) }
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var searchOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var focusSearch by remember { mutableStateOf(false) }
    var memories by remember(query,day,topicsOnly) { mutableStateOf<List<MemoryTimelineEntry>>(emptyList()) }
    var requestedPages by remember(query,day,topicsOnly) { mutableIntStateOf(1) }
    var retry by remember { mutableIntStateOf(0) }
    var more by remember(query,day,topicsOnly) { mutableStateOf(false) }
    var error by remember(query,day,topicsOnly) { mutableStateOf(false) }
    var loadedRevision by remember(query,day,topicsOnly) { mutableStateOf<Triple<Long, Long, Int>?>(null) }
    var requestGeneration by remember { mutableLongStateOf(0) }
    var loading by remember(query,day,topicsOnly) { mutableStateOf(true) }
    val listState = remember(day, query, topicsOnly) { androidx.compose.foundation.lazy.LazyListState() }
    var initiallyPositioned by remember(day, query, topicsOnly) { mutableStateOf(false) }
    LaunchedEffect(query, day, topicsOnly, revision, topicRevision, resumeRevision, requestedPages, retry) {
        val request = ++requestGeneration
        loading = true
        try {
            if (query.isNotBlank()) kotlinx.coroutines.delay(250)
            val keepThrough = if (query.isBlank()) memories.lastOrNull() else null
            val page = loadTimelinePages(requestedPages, 50, keepThrough,
                reached = { row, old -> row.startedAt < old.startedAt || (row.startedAt == old.startedAt && row.id <= old.id) },
                initialRows = if (loadedRevision == Triple(revision, topicRevision, resumeRevision)) memories else emptyList(),
                fetch = { offset, cursor ->
                    MemoryTopics.timeline(context, cursor?.startedAt ?: Long.MAX_VALUE, cursor?.id ?: "\uffff", day, topicsOnly, query.trim())
                })
            val newMemories = page.rows.distinctBy { it.id }
            val resumed = loadedRevision?.third != resumeRevision
            val stayAtTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
            memories = newMemories
            if (!initiallyPositioned || resumed || stayAtTop) {
                listState.requestScrollToItem(0)
                initiallyPositioned = true
            }

            loadedRevision = Triple(revision, topicRevision, resumeRevision)
            more = page.hasMore
            error = false
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = true }
        finally { if (requestGeneration == request) loading = false }
    }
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

val selectedTopic = memories.firstOrNull { it.topic?.id == selectedTopicId }?.topic
if (selectedDaily != null) {
    DailyMemoryDetail(com.locusable.admh.domain.memory.DailySummaryContent.decode(selectedDaily!!), day) { selectedDaily = null }
} else if (selectedTopic != null) {
    val sameDay = memoryTime(selectedTopic.startedAt, "yyyy-MM-dd") == memoryTime(selectedTopic.endedAt, "yyyy-MM-dd")
    val time = memoryTime(selectedTopic.startedAt, "MM-dd HH:mm") + "–" +
        memoryTime(selectedTopic.endedAt, if (sameDay) "HH:mm" else "MM-dd HH:mm")
    CompositionLocalProvider(com.locusable.admh.ui.components.LocalSearchQuery provides query) {
        TopicTranscriptScreen(selectedTopic, hideShort, day,
            selectedTopic.displayTitle.ifBlank { appText(R.string.memory_topic_untitled) }, time) { selectedTopicId = null }
    }
} else {
    SettingsScaffold(onBack = onBack) { padding ->
        com.locusable.admh.ui.components.AppCollectionList(listState, padding, itemSpacing = if (topicsOnly) 12.dp else 4.dp, header = {
            SettingsPageTitle(appText(R.string.all_day_memory), actions = { com.locusable.admh.ui.components.CollectionSearchToggle(searchOpen) { searchOpen = !searchOpen; focusSearch = searchOpen; if (!searchOpen) query = "" } })
            if (searchOpen) com.locusable.admh.ui.components.CollectionSearchField(query, { query = it.take(300) }, focusSearch) { focusSearch = false }
            MemoryDaySelector(day.date, today, Triple(revision, summaryRevision, zone),
                loadMarkers = { month -> com.locusable.admh.data.memory.MemoryCalendarStore.month(context, month, zone, true) }
            ) { selectedDate = it.toString() }
            MemoryViewSwitch(topicsOnly) { topicsOnly = it }
        }) {
            if (topicsOnly && query.isBlank() && visibleMemories.isEmpty()) item(key = "daily-summary") { DailyMemoryCard(day) { json -> selectedDaily = json } }
            if (error) item { com.locusable.admh.ui.components.AppRetryButton { retry++ } }
            if (!loading && !error && !more && visibleMemories.isEmpty()) item { com.locusable.admh.ui.components.AppEmptyState(appText(if (query.isNotBlank() || memories.isNotEmpty()) R.string.no_results else if (topicsOnly) R.string.memory_topics_empty else R.string.collection_empty), onClear = if (query.isNotBlank()) ({ query = "" }) else null) }
            itemsIndexed(visibleMemories, key = { _, entry -> "$selectedDate-${entry.id}" }) { index, entry ->
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (topicsOnly && index == 0 && query.isBlank()) DailyMemoryCard(day) { json -> selectedDaily = json }
                val topic = entry.topic
                if (topic != null) CompositionLocalProvider(com.locusable.admh.ui.components.LocalSearchQuery provides query) { MemoryTopicCard(topic) { selectedTopicId = topic.id } }
                else {
                    CompositionLocalProvider(com.locusable.admh.ui.components.LocalSearchQuery provides query) {
                        val older = entry.memory ?: return@CompositionLocalProvider
                        val newer = visibleMemories.getOrNull(index - 1)?.memory
                        val sameSession = newer != null && newer.sessionId == older.sessionId
                        val gap = newer?.let { it.startedAt - older.endedAt } ?: 0L
                        val sameSpeaker = speakerRecognition && sameSession && gap in 0L..30_000L &&
                            older.speaker.status == "matched" && newer?.speaker?.status == "matched" &&
                            older.speaker.id != null && older.speaker.id == newer.speaker.id
                        val timeBreak = newer != null && (!sameSession || gap >= 5 * 60_000L)
                        if (timeBreak) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                            )
                        }
                        Column(Modifier.padding(top = if (!timeBreak && newer != null && !sameSpeaker) 12.dp else 0.dp)) {
                            MemoryTranscriptContent(older, showTime = !sameSpeaker, parts = entry.transcriptParts,
                                speakerRecognition = speakerRecognition, flowZone = day.zone)
                        }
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
}
