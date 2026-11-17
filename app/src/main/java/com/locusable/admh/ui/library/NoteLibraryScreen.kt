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
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.ui.cards.RecordCardContent
import com.locusable.admh.ui.cards.recordContainerColor
import com.locusable.admh.ui.cards.recordForegroundColor
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.settings.SettingsPageTitle

@Composable
internal fun NoteLibraryScreen(records: List<CardRecord>, archived: Boolean,
    padding: PaddingValues, onArchive: (CardRecord) -> Unit, onBack: () -> Unit,
    showBack: Boolean = false) {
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
    val notes = remember(records, archived) { records.filter {
        it.intakeComplete
    } }
    val calendarContext = androidx.compose.ui.platform.LocalContext.current
    val summaryRevision by com.locusable.admh.data.memory.DailyMemoryStore.changes.collectAsState()
    val contentDays = remember(notes, zone) {
        notes.map { java.time.Instant.ofEpochMilli(it.createdAt).atZone(zone).toLocalDate() }.toSet()
    }
    val dayNotes = remember(notes, day) { notes.filter { day.contains(it.createdAt) } }
    val matchingNotes = remember(dayNotes, query) {
        val term = query.trim()
        dayNotes.filter { note ->
            com.locusable.admh.ui.cards.cardSearchText(note).any { it.contains(term, ignoreCase = true) }
        }
    }
    val filtered = matchingNotes
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(day, query) { listState.scrollToItem(0) }
    com.locusable.admh.ui.components.AppCollectionList(listState, padding, Modifier.testTag("note-library"), header = {
        SettingsPageTitle(appText(R.string.note_library))
        com.locusable.admh.ui.components.AppSearchField(query, { query = it }, appText(R.string.collection_search))
        MemoryDaySelector(day.date, today, Triple(contentDays, summaryRevision, zone),
            loadMarkers = { month ->
                contentDays.filter { java.time.YearMonth.from(it) == month }
                    .associateWith { com.locusable.admh.domain.memory.CalendarDayStatus.CONTENT } +
                    com.locusable.admh.data.memory.MemoryCalendarStore.month(calendarContext, month, zone, false)
            }
        ) { selectedDate = it.toString() }

    }) {
        if (filtered.isEmpty()) item(key = "empty") {
            com.locusable.admh.ui.components.AppEmptyState(
                appText(if (query.isNotBlank()) R.string.no_results else R.string.collection_empty))
        }
            items(filtered, key = { it.id }) { note ->
                Surface(Modifier.fillMaxWidth().testTag("note-${note.id}"), shape = com.locusable.admh.ui.components.AppShapes.container,
                    color = recordContainerColor(), contentColor = recordForegroundColor()) {
                    CompositionLocalProvider(com.locusable.admh.ui.components.LocalSearchQuery provides query) {
                        RecordCardContent(note, onArchive)
                    }
                }
            }
    }
}
