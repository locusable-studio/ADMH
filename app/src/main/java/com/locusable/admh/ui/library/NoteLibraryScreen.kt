package com.locusable.admh.ui.library

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.locusable.admh.AppLanguage
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.ui.cards.RecordCardContent
import com.locusable.admh.ui.cards.recordContainerColor
import com.locusable.admh.ui.cards.recordForegroundColor
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.settings.SettingsPageTitle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun NoteLibraryScreen(records: List<CardRecord>, archived: Boolean,
    padding: PaddingValues, onArchive: (CardRecord) -> Unit, onBack: () -> Unit,
    onSetColor: (suspend (String, Int) -> Boolean)? = null,
    onOpenSettings: (() -> Unit)? = null,
    showBack: Boolean = false) {
    var query by rememberSaveable(archived) { mutableStateOf("") }
    var color by remember { mutableStateOf<NoteColorFilter?>(null) }
    var type by remember { mutableStateOf<NoteTypeFilter?>(null) }
    var showFilters by remember { mutableStateOf(false) }
    val notes = remember(records, archived) { records.filter {
        it.intakeComplete
    } }
    val filtered = remember(notes, query, color, type) {
        val term = query.trim()
        notes.filter { note ->
            (color == null || noteColorFilter(note) == color) && (type == null || noteTypeFilter(note) == type) &&
                (listOf(note.text, note.title, note.reminderTitle, note.measurementEntry?.metric.orEmpty(),
                    note.measurementEntry?.quantity.orEmpty(), note.ledgerEntry?.amountLabel.orEmpty(),
                    note.ledgerEntry?.people?.joinToString().orEmpty(), note.ledgerEntry?.items?.joinToString().orEmpty()) +
                    note.tags + note.items.flatMap { listOf(it.name, it.location) }).any { it.contains(term, ignoreCase = true) }
        }
    }
    val today = LocalDate.now()
    val groups = remember(filtered, today) { filtered.groupBy { note ->
        val day = Instant.ofEpochMilli(note.createdAt).atZone(ZoneId.systemDefault()).toLocalDate()
        when (day) {
            today -> appText(R.string.today)
            today.minusDays(1) -> appText(R.string.yesterday)
            else -> day.format(DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(AppLanguage.locale()))
        }
    } }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LazyColumn(state = listState, modifier = Modifier.widthIn(max = 720.dp).fillMaxSize().imePadding().testTag("note-library"),
        contentPadding = padding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "title") { SettingsPageTitle(appText(R.string.note_library), description = appText(R.string.note_library_description), actions = {
            if (onOpenSettings != null) IconButton(onClick = onOpenSettings) {
                AppIcon(R.drawable.ic_settings, appText(R.string.settings))
            }
        }) }
        run {
            item(key = "search") { com.locusable.admh.ui.components.AppSearchField(query, { query = it }, appText(R.string.search_notes)) }
            if (notes.isNotEmpty()) item(key = "filters") {
                NoteLibraryToolbar(notes.map(::noteColorFilter).distinct().sortedBy { it.index }, color, showFilters,
                    enabled = true, onToggleFilters = { showFilters = !showFilters },
                    onFilter = { color = it },
                    types = notes.map(::noteTypeFilter).distinct().sortedBy { it.ordinal }, selectedType = type,
                    onTypeFilter = { type = it })
            }
        }
        if (filtered.isEmpty()) item(key = "empty") {
            com.locusable.admh.ui.components.AppEmptyState(
                appText(if (query.isNotBlank() || color != null || type != null) R.string.no_results else R.string.empty_notes),
                if (query.isNotBlank()) appText(R.string.search_again) else null)
        }
        groups.forEach { (date, entries) ->
            item(key = "date-$date") { Text(date, Modifier.padding(start = 8.dp, top = 12.dp).semantics { heading() },
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
            items(entries, key = { it.id }) { note ->
                Surface(Modifier.fillMaxWidth().testTag("note-${note.id}"), shape = com.locusable.admh.ui.components.AppShapes.container,
                    color = recordContainerColor(note.category, note.colorIndex), contentColor = recordForegroundColor(note.category, note.colorIndex)) {
                    RecordCardContent(note, onArchive, showColors = !note.archived, onSetColor = onSetColor)
                }
            }
        }
    }
}
