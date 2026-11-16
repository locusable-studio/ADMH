package com.locusable.admh.capture

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
    val displayPreferences = remember(context) { context.getSharedPreferences("memory-display", android.content.Context.MODE_PRIVATE) }
    var hideShort by remember { mutableStateOf(displayPreferences.getBoolean("hide-single-character", false)) }
    val revision by MemoryStore.changes.collectAsState()
    val vectorRevision by MemoryVectors.changes.collectAsState()
    val topicRevision by MemoryTopics.changes.collectAsState()
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val searchRevision = if (query.isNotBlank()) vectorRevision else 0L
    var memories by remember(query,day) { mutableStateOf<List<MemoryTimelineEntry>>(emptyList()) }
    var requestedPages by remember(query,day) { mutableIntStateOf(1) }
    var retry by remember { mutableIntStateOf(0) }
    var more by remember(query,day) { mutableStateOf(false) }
    var error by remember(query,day) { mutableStateOf(false) }
    var requestGeneration by remember { mutableLongStateOf(0) }
    var loading by remember(query,day) { mutableStateOf(true) }
    LaunchedEffect(query, day, revision, searchRevision, topicRevision, requestedPages, retry) {
        val request = ++requestGeneration
        loading = true
        try {
            if (query.isNotBlank()) kotlinx.coroutines.delay(250)
            val keepThrough = if (query.isBlank()) memories.lastOrNull() else null
            val page = loadTimelinePages(requestedPages, 50, keepThrough,
                reached = { row, old -> row.startedAt < old.startedAt || (row.startedAt == old.startedAt && row.id <= old.id) },
                fetch = { offset, cursor ->
                    if (query.isNotBlank()) MemoryVectors.search(context, query.trim(), after = day.start, before = day.end, offset = offset, limit = 50).map {
                        MemoryTimelineEntry("raw-${it.id}", it.startedAt, memory = it, hiddenByShortFilter = isSingleCharacterMemory(it.text))
                    }
                    else MemoryTopics.timeline(context, cursor?.startedAt ?: Long.MAX_VALUE, cursor?.id ?: "\uffff", day)
                })
            val newMemories = page.rows.distinctBy { it.id }
            memories = newMemories
            more = page.hasMore
            error = false
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = true }
        finally { if (requestGeneration == request) loading = false }
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(day,query) { listState.scrollToItem(0) }
    val visibleMemories = remember(memories, hideShort) {
        groupMemoryTimeline(if (hideShort) memories.filterNot { it.hiddenByShortFilter } else memories)
    }
    MaterialTheme {

    SettingsScaffold(bottomBar = { SettingsBottomBack(backTitle, onBack) }) { padding ->
        LazyColumn(state = listState, modifier = Modifier.widthIn(max = 720.dp).fillMaxSize(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { SettingsPageTitle(appText(R.string.all_day_memory), description = appText(R.string.memory_raw_hint)) }
            item { com.locusable.admh.ui.components.AppSearchField(query, { query = it.take(300) }, appText(R.string.search_memory)) }
            item(key = "short-filter") {
                com.locusable.admh.ui.settings.SettingsGroup {
                    com.locusable.admh.ui.settings.OptionSwitch(
                        appText(R.string.memory_short_filter), appText(R.string.memory_short_filter_hint), hideShort) {
                        hideShort = it
                        displayPreferences.edit().putBoolean("hide-single-character", it).apply()
                    }
                }
            }
            item(key = "day-selector") { MemoryDaySelector(day.date, today) { selectedDate = it.toString() } }
            if (query.isBlank()) item(key = "daily-summary") { DailyMemoryCard(day) }
            if (error) item { com.locusable.admh.ui.components.AppErrorState(appText(R.string.read_failed)) { retry++ } }
            if (!loading && !error && visibleMemories.isEmpty()) item { com.locusable.admh.ui.components.AppEmptyState(appText(if (query.isNotBlank() || memories.isNotEmpty()) R.string.no_results else R.string.memory_empty), if (hideShort && memories.isNotEmpty()) appText(R.string.memory_short_filter_empty) else if (query.isNotBlank()) appText(R.string.search_again) else null) }
            items(visibleMemories, key = { "$selectedDate-${it.id}" }) { entry ->
                val topic = entry.topic
                if (topic != null) MemoryTopicCard(topic, hideShort, day)
                else if (query.isBlank()) PendingMemoryCard(checkNotNull(entry.memory), entry.transcriptParts)
                else {
                    Card(Modifier.fillMaxWidth(), shape = com.locusable.admh.ui.components.AppShapes.container,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Box(Modifier.padding(16.dp)) { MemoryTranscriptContent(checkNotNull(entry.memory), parts = entry.transcriptParts) }
                    }
                }
            }
            if (more) item { OutlinedButton(onClick = { requestedPages = maxOf(requestedPages, (memories.size + 49) / 50) + 1 }, enabled = !loading, modifier = Modifier.fillMaxWidth()) { Text(appText(R.string.memory_load_more)) } }
        }
    }
    }
}
