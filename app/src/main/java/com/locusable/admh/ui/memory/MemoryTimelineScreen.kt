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
import com.locusable.admh.data.memory.MemoryProcessingQueue
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.memory.MemoryTopics
import com.locusable.admh.data.settings.HIDE_SHORT_MEMORIES
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.MemoryTimelineEntry
import com.locusable.admh.domain.memory.isSingleCharacterMemory
import com.locusable.admh.ui.settings.SettingsPageTitle
import com.locusable.admh.ui.settings.SettingsScaffold
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun MemoryTimelineScreen(initialTopicId: String? = null, onTopicDismissed: () -> Unit = {}, onBack: () -> Unit) {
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
    var selectedTopicId by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(initialTopicId) }
    var selectedDaily by androidx.compose.runtime.saveable.rememberSaveable(day) { mutableStateOf<String?>(null) }
    val hideShort = HIDE_SHORT_MEMORIES
    val speakerRecognition = com.locusable.admh.ui.settings.rememberSpeakerRecognitionEnabled()
    val revision by MemoryStore.changes.collectAsState()
    val summaryRevision by com.locusable.admh.data.memory.DailyMemoryStore.changes.collectAsState()
    var topicsOnly by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(true) }
    val errorRevision by MemoryProcessingQueue.errorsChanged.collectAsState()
    val blockedHead by produceState<Pair<Long, String>?>(null, errorRevision, resumeRevision, topicsOnly) {
        value = if (topicsOnly) MemoryProcessingQueue.blockedHead(context) else null
    }
    val topicRevision = if (topicsOnly) MemoryTopics.changes.collectAsState().value else 0L
    val showAudioTags = com.locusable.admh.data.settings.rememberShowAudioTags()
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
    var positionAtTop by remember(day, query, topicsOnly) { mutableStateOf(true) }
    var visibleMemories by remember(query, day, topicsOnly) { mutableStateOf<List<MemoryTimelineEntry>>(emptyList()) }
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
            if (resumed) positionAtTop = true
            if (resumed && memories == newMemories && visibleMemories.isNotEmpty()) {
                listState.requestScrollToItem(0)
                positionAtTop = false
            }
            memories = newMemories

            loadedRevision = Triple(revision, topicRevision, resumeRevision)
            more = page.hasMore
            error = false
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = true }
        finally { if (requestGeneration == request) loading = false }
    }
    val displayInput = memories to hideShort
    var displayedInput by remember(query, day, topicsOnly) { mutableStateOf<Pair<List<MemoryTimelineEntry>, Boolean>?>(null) }
    LaunchedEffect(query, day, topicsOnly, displayInput, speakerRecognition) {
        val rowsToShow = withContext(Dispatchers.Default) {
            val (rows, hideShortRows) = displayInput
            val mergeTurns = speakerRecognition && !topicsOnly && query.isBlank()
            val entries = groupMemoryTimeline(rows.filter { entry ->
                entry.hasContent && (mergeTurns || !hideShortRows || !entry.hiddenByShortFilter) &&
                    (entry.memory?.let { com.locusable.admh.domain.text.hasTranscriptContent(it.text) } ?: true)
            })
            if (!mergeTurns) entries
            else groupTranscriptTurns(entries) { it.memory }.mapNotNull { turn ->
                val visible = if (!hideShortRows) turn else turn.mapNotNull { entry ->
                    val parts = entry.transcriptParts.filterNot { isSingleCharacterMemory(it.text) }
                    entry.copy(transcriptParts = parts).takeIf { parts.isNotEmpty() || entry.topic != null }
                }
                visible.firstOrNull()?.let { newest ->
                    newest.copy(transcriptParts = visible.asReversed().flatMap { it.transcriptParts })
                }
            }
        }
        val stayAtTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
        if (rowsToShow.isNotEmpty() && (positionAtTop || stayAtTop)) {
            listState.requestScrollToItem(0)
            positionAtTop = false
        }
        visibleMemories = rowsToShow
        displayedInput = displayInput
    }
    val preparingRows = displayedInput != displayInput
    com.locusable.admh.ui.components.AutoPagination(listState,
        enabled = more && !loading && !preparingRows && !error, pageKey = listOf(day, query, topicsOnly, memories.lastOrNull()?.id)) {
        loading = true
        requestedPages = maxOf(requestedPages, (memories.size + 49) / 50) + 1
    }
    MaterialTheme {

val linkedTopic by produceState<com.locusable.admh.domain.memory.MemoryTopic?>(null, initialTopicId, topicRevision) {
    value = initialTopicId?.let { id ->
        try { com.locusable.admh.data.session.SessionStore.read(context) { db -> MemoryTopics.topic(db, id) } }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { null }
    }
}
LaunchedEffect(linkedTopic) {
    linkedTopic?.takeIf { it.id == selectedTopicId }?.let {
        selectedDate = java.time.Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate().toString()
    }
}
val selectedTopic = memories.firstOrNull { it.topic?.id == selectedTopicId }?.topic
    ?: linkedTopic?.takeIf { it.id == selectedTopicId }
if (selectedDaily != null) {
    DailyMemoryDetail(com.locusable.admh.domain.memory.DailySummaryContent.decode(selectedDaily!!), day) { selectedDaily = null }
} else if (selectedTopic != null) {
    val sameDay = memoryTime(selectedTopic.startedAt, "yyyy-MM-dd") == memoryTime(selectedTopic.endedAt, "yyyy-MM-dd")
    val time = memoryTime(selectedTopic.startedAt, "MM-dd HH:mm") + "–" +
        memoryTime(selectedTopic.endedAt, if (sameDay) "HH:mm" else "MM-dd HH:mm")
    CompositionLocalProvider(com.locusable.admh.ui.components.LocalSearchQuery provides query) {
        TopicTranscriptScreen(selectedTopic, hideShort, day,
            selectedTopic.displayTitle.ifBlank { appText(R.string.memory_topic_untitled) }, time) {
                selectedTopicId = null
                onTopicDismissed()
            }
    }
} else {
    val dateAndView: @Composable ColumnScope.() -> Unit = {
        MemoryDaySelector(day.date, today, Triple(revision, summaryRevision, zone),
            loadMarkers = { month -> com.locusable.admh.data.memory.MemoryCalendarStore.month(context, month, zone, true) }
        ) { selectedDate = it.toString() }
        MemoryViewSwitch(topicsOnly) { topicsOnly = it }
    }
    SettingsScaffold(onBack = onBack) { padding ->
        com.locusable.admh.ui.components.AppCollectionList(listState, padding, itemSpacing = 12.dp, header = {
            SettingsPageTitle(appText(R.string.all_day_memory), actions = { com.locusable.admh.ui.components.CollectionSearchToggle(searchOpen) { searchOpen = !searchOpen; focusSearch = searchOpen; listState.requestScrollToItem(0); if (!searchOpen) query = "" } })
            if (searchOpen) com.locusable.admh.ui.components.CollectionSearchField(query, { query = it.take(300) }, focusSearch) { focusSearch = false }
            if (!searchOpen) dateAndView()
        }, scrollingHeader = dateAndView.takeIf { searchOpen }) {
            if (topicsOnly && query.isBlank() && visibleMemories.isEmpty()) item(key = "daily-summary") { DailyMemoryCard(day) { json -> selectedDaily = json } }
            if (topicsOnly && query.isBlank()) blockedHead?.let { (id, reason) ->
                item(key = "queue-error") {
                    Text(appText(R.string.memory_queue_retry, id, com.locusable.admh.localizedMessage(reason)),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            if (error) item { com.locusable.admh.ui.components.AppRetryButton { retry++ } }
            if (!loading && !preparingRows && !error && !more && visibleMemories.isEmpty()) item { com.locusable.admh.ui.components.AppEmptyState(appText(if (query.isNotBlank() || memories.isNotEmpty()) R.string.no_results else if (topicsOnly) R.string.memory_topics_empty else R.string.collection_empty), onClear = if (query.isNotBlank()) ({ query = "" }) else null) }
            itemsIndexed(visibleMemories, key = { _, entry -> "$selectedDate-${entry.id}" }) { index, entry ->
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (topicsOnly && index == 0 && query.isBlank()) DailyMemoryCard(day) { json -> selectedDaily = json }
                val topic = entry.topic
                if (topic != null) CompositionLocalProvider(com.locusable.admh.ui.components.LocalSearchQuery provides query) { MemoryTopicCard(topic) { selectedTopicId = topic.id } }
                else {
                    CompositionLocalProvider(com.locusable.admh.ui.components.LocalSearchQuery provides query) {
                        MemoryTranscriptContent(entry.transcriptParts.first(), entry.transcriptParts,
                            speakerRecognition, day.zone, showAudioTags)
                    }
                }
            }
            }
            if (loading || preparingRows || more) item(key = "pagination") {
                Box(Modifier.fillMaxWidth().height(32.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
                    if (loading || preparingRows) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }
        }
    }
    }
    }
}
