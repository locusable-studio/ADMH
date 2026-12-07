package com.locusable.admh.ui.library

import com.locusable.admh.ui.memory.MemoryDaySelector
import com.locusable.admh.domain.memory.MemoryDay

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.ui.cards.RecordCardContent
import com.locusable.admh.ui.cards.recordContainerColor
import com.locusable.admh.ui.cards.recordForegroundColor
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.settings.SettingsPageTitle

@Composable
internal fun NoteLibraryScreen(records: List<CardRecord>, archived: Boolean,
    padding: PaddingValues, onArchive: (CardRecord) -> Unit, onBack: () -> Unit,
    showBack: Boolean = false, targetNoteId: String? = null) {
    var today by remember { mutableStateOf(java.time.LocalDate.now()) }
    var zone by remember { mutableStateOf(java.time.ZoneId.systemDefault()) }
    var selectedDate by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(today.toString()) }
    val day = com.locusable.admh.domain.memory.MemoryDay(java.time.LocalDate.parse(selectedDate), zone)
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
    var query by rememberSaveable(archived) { mutableStateOf("") }
    var searchOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var focusSearch by remember { mutableStateOf(false) }
    val notes = remember(records, archived) { records.filter {
        it.intakeComplete
    } }
    val calendarContext = androidx.compose.ui.platform.LocalContext.current
    val summaryRevision by com.locusable.admh.data.memory.DailyMemoryStore.changes.collectAsState()
    val contentDays = remember(notes, zone) {
        notes.map { java.time.Instant.ofEpochMilli(it.createdAt).atZone(zone).toLocalDate() }.toSet()
    }
    val dayNotes = remember(notes, day) { notes.filter { day.contains(it.createdAt) } }
    val sourceIds = remember(dayNotes) { dayNotes.flatMap { it.memorySources }.toSet() }
    val selfSources = if (sourceIds.isEmpty()) emptySet() else {
        val memoryRevision by MemoryStore.changes.collectAsState()
        val matched by produceState(emptySet<String>(), calendarContext, sourceIds, memoryRevision) {
            value = try { MemoryStore.matchedSelfSourceIds(calendarContext, sourceIds) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { emptySet() }
        }
        matched
    }
    val matchingNotes = remember(dayNotes, query) {
        val term = query.trim()
        dayNotes.filter { note ->
            com.locusable.admh.ui.cards.cardSearchText(note).any { it.contains(term, ignoreCase = true) }
        }
    }
    val filtered = matchingNotes
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    var targetPositioned by rememberSaveable(targetNoteId) { mutableStateOf(false) }
    val target = notes.firstOrNull { it.id == targetNoteId }
    var lastDate by rememberSaveable { mutableStateOf(selectedDate) }
    var lastQuery by rememberSaveable { mutableStateOf(query) }
    LaunchedEffect(target?.id, day, query) {
        val filtersChanged = lastDate != selectedDate || lastQuery != query
        lastDate = selectedDate
        lastQuery = query
        if (target == null || targetPositioned) {
            if (filtersChanged) listState.requestScrollToItem(0)
            return@LaunchedEffect
        }
        val targetDate = java.time.Instant.ofEpochMilli(target.createdAt).atZone(zone).toLocalDate()
        if (day.date != targetDate) {
            selectedDate = targetDate.toString()
        } else {
            val index = filtered.indexOfFirst { it.id == target.id }
            if (index >= 0) {
                listState.requestScrollToItem(index + if (searchOpen) 1 else 0)
                targetPositioned = true
            } else {
                query = ""
            }
        }
    }
    val dateSelector: @Composable ColumnScope.() -> Unit = {
        MemoryDaySelector(day.date, today, Triple(contentDays, summaryRevision, zone),
            loadMarkers = { month ->
                contentDays.filter { java.time.YearMonth.from(it) == month }
                    .associateWith { com.locusable.admh.domain.memory.CalendarDayStatus.CONTENT } +
                    com.locusable.admh.data.memory.MemoryCalendarStore.month(calendarContext, month, zone, false)
            }
        ) { selectedDate = it.toString() }
    }
    com.locusable.admh.ui.components.AppCollectionList(listState, padding, Modifier.testTag("note-library"), header = {
        SettingsPageTitle(appText(R.string.note_library), actions = { com.locusable.admh.ui.components.CollectionSearchToggle(searchOpen) { searchOpen = !searchOpen; focusSearch = searchOpen; listState.requestScrollToItem(0); if (!searchOpen) query = "" } })
        if (searchOpen) com.locusable.admh.ui.components.CollectionSearchField(query, { query = it }, focusSearch) { focusSearch = false }
        if (!searchOpen) dateSelector()
    }, scrollingHeader = dateSelector.takeIf { searchOpen }) {
        if (filtered.isEmpty()) item(key = "empty") {
            com.locusable.admh.ui.components.AppEmptyState(
                appText(if (query.isNotBlank()) R.string.no_results else R.string.collection_empty), onClear = if (query.isNotBlank()) ({ query = "" }) else null)
        }
            items(filtered, key = { it.id }) { note ->
                Surface(Modifier.fillMaxWidth().testTag("note-${note.id}"), shape = com.locusable.admh.ui.components.AppShapes.container,
                    color = recordContainerColor(), contentColor = recordForegroundColor()) {
                    CompositionLocalProvider(com.locusable.admh.ui.components.LocalSearchQuery provides query) {
                        RecordCardContent(note, onArchive, hasSelfParticipation = note.memorySources.any(selfSources::contains))
                    }
                }
            }
    }
}
