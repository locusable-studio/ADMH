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
    onSetColor: (suspend (String, Int) -> Boolean)? = null,
    onOpenSettings: (() -> Unit)? = null,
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
    var color by remember { mutableStateOf<NoteColorFilter?>(null) }
    var type by remember { mutableStateOf<NoteTypeFilter?>(null) }
    var showFilters by remember { mutableStateOf(false) }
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
                (listOf(note.text, note.title, note.reminderTitle, note.measurementEntry?.metric.orEmpty(),
                    note.measurementEntry?.quantity.orEmpty(), note.ledgerEntry?.amountLabel.orEmpty(),
                    note.ledgerEntry?.people?.joinToString().orEmpty(), note.ledgerEntry?.items?.joinToString().orEmpty()) +
                    note.tags + note.items.flatMap { listOf(it.name, it.location) }).any { it.contains(term, ignoreCase = true) }
        }
    }
    val selectedType = type?.takeIf { value -> matchingNotes.any { noteTypeFilter(it) == value } }
    val selectedColor = color?.takeIf { value -> matchingNotes.any {
        noteColorFilter(it) == value && (selectedType == null || noteTypeFilter(it) == selectedType)
    } }
    val colors = remember(matchingNotes, selectedType) {
        matchingNotes.filter { selectedType == null || noteTypeFilter(it) == selectedType }
            .map(::noteColorFilter).distinct().sortedBy { it.index }
    }
    val types = remember(matchingNotes, selectedColor) {
        matchingNotes.filter { selectedColor == null || noteColorFilter(it) == selectedColor }
            .map(::noteTypeFilter).distinct().sortedBy { it.ordinal }
    }
    LaunchedEffect(selectedColor, selectedType, matchingNotes.isEmpty()) {
        color = selectedColor
        type = selectedType
        if (matchingNotes.isEmpty()) showFilters = false
    }
    val filtered = remember(matchingNotes, selectedColor, selectedType) {
        matchingNotes.filter { note ->
            (selectedColor == null || noteColorFilter(note) == selectedColor) &&
                (selectedType == null || noteTypeFilter(note) == selectedType)
        }
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(day, query, color, type) { listState.scrollToItem(0) }
    LazyColumn(state = listState, modifier = Modifier.widthIn(max = 720.dp).fillMaxSize().imePadding().testTag("note-library"),
        contentPadding = padding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "title") { SettingsPageTitle(appText(R.string.note_library), actions = {
            if (onOpenSettings != null) IconButton(onClick = onOpenSettings) {
                AppIcon(R.drawable.ic_settings, appText(R.string.settings))
            }
        }) }
        run {
            item(key = "search") { com.locusable.admh.ui.components.AppSearchField(query, { query = it }, appText(R.string.search_notes)) }
            item(key = "day-selector") { com.locusable.admh.ui.memory.MemoryDaySelector(day.date, today, Triple(contentDays, summaryRevision, zone),
                loadMarkers = { month ->
                    contentDays.filter { java.time.YearMonth.from(it) == month }
                        .associateWith { com.locusable.admh.domain.memory.CalendarDayStatus.CONTENT } +
                        com.locusable.admh.data.memory.MemoryCalendarStore.month(calendarContext, month, zone, false)
                }
            ) { selectedDate = it.toString() } }
            if (matchingNotes.isNotEmpty()) item(key = "filters") {
                NoteLibraryToolbar(colors, selectedColor, showFilters,
                    enabled = true, onToggleFilters = { showFilters = !showFilters },
                    onFilter = { color = it },
                    types = types, selectedType = selectedType,
                    onTypeFilter = { type = it })
            }
        }
        if (filtered.isEmpty()) item(key = "empty") {
            com.locusable.admh.ui.components.AppEmptyState(
                appText(if (query.isNotBlank() || selectedColor != null || selectedType != null) R.string.no_results else R.string.empty_notes))
        }
            items(filtered, key = { it.id }) { note ->
                Surface(Modifier.fillMaxWidth().testTag("note-${note.id}"), shape = com.locusable.admh.ui.components.AppShapes.container,
                    color = recordContainerColor(note.category, note.colorIndex), contentColor = recordForegroundColor(note.category, note.colorIndex)) {
                    RecordCardContent(note, onArchive, showColors = !note.archived, onSetColor = onSetColor)
                }
            }
    }
}
