package com.locusable.cuip.ui.library

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.locusable.cuip.AppLanguage
import com.locusable.cuip.R
import com.locusable.cuip.appText
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.ui.cards.RecordCardContent
import com.locusable.cuip.ui.cards.recordContainerColor
import com.locusable.cuip.ui.cards.recordForegroundColor
import com.locusable.cuip.ui.common.AppIcon
import com.locusable.cuip.ui.settings.SettingsPageTitle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun NoteLibraryScreen(records: List<CardRecord>, archived: Boolean, selectedId: String?,
    padding: PaddingValues, onArchive: (CardRecord) -> Unit, onBack: () -> Unit,
    onSetColor: (suspend (String, Int) -> Boolean)? = null, onTargetHandled: () -> Unit = {},
    onOpenSettings: (() -> Unit)? = null, settingsNeedsAction: Boolean = false) {
    var query by rememberSaveable(archived, selectedId) { mutableStateOf("") }
    var color by remember { mutableStateOf<NoteColorFilter?>(null) }
    var type by remember { mutableStateOf<NoteTypeFilter?>(null) }
    var showFilters by remember { mutableStateOf(false) }
    val notes = remember(records, archived, selectedId) { records.filter {
        it.intakeComplete && if (selectedId != null) it.id == selectedId else it.archived == archived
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
    val focus = LocalFocusManager.current
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(selectedId, notes.isNotEmpty()) { if (selectedId != null && notes.isNotEmpty()) {
        listState.scrollToItem(0)
        onTargetHandled()
    } }
    LazyColumn(state = listState, modifier = Modifier.widthIn(max = 720.dp).fillMaxSize().imePadding().testTag("note-library"),
        contentPadding = padding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "title") { SettingsPageTitle(appText(when {
            selectedId != null -> R.string.record_details
            archived -> R.string.archive_records
            else -> R.string.note_library
        }), if (selectedId != null || archived) onBack else null, actions = {
            if (onOpenSettings != null) IconButton(onClick = onOpenSettings) {
                BadgedBox(badge = { if (settingsNeedsAction) com.locusable.cuip.ui.settings.SettingsAttentionDot(MaterialTheme.colorScheme.primary) }) {
                    AppIcon(R.drawable.ic_settings, appText(R.string.settings))
                }
            }
        }) }
        if (selectedId == null) {
            item(key = "search") { TextField(query, { query = it }, singleLine = true,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = appText(if (archived) R.string.search_archive else R.string.search_notes) },
                shape = RoundedCornerShape(24.dp),
                placeholder = { Text(appText(if (archived) R.string.search_archive else R.string.search_notes)) },
                leadingIcon = { AppIcon(R.drawable.ic_search) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { AppIcon(R.drawable.ic_close, appText(R.string.clear_search)) } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                colors = TextFieldDefaults.colors(focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent)) }
            if (notes.isNotEmpty()) item(key = "filters") {
                NoteLibraryToolbar(notes.map(::noteColorFilter).distinct().sortedBy { it.index }, color, showFilters,
                    enabled = true, onToggleFilters = { showFilters = !showFilters },
                    onFilter = { color = it },
                    types = notes.map(::noteTypeFilter).distinct().sortedBy { it.ordinal }, selectedType = type,
                    onTypeFilter = { type = it })
            }
        }
        if (filtered.isEmpty()) item(key = "empty") {
            Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(appText(if (query.isNotBlank() || color != null || type != null || selectedId != null) R.string.no_results
                    else if (archived) R.string.empty_archive else R.string.empty_notes), style = MaterialTheme.typography.titleLarge)
                Text(appText(if (query.isNotBlank()) R.string.search_again else if (archived) R.string.archive_hint else R.string.empty_notes_hint),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        groups.forEach { (date, entries) ->
            item(key = "date-$date") { Text(date, Modifier.padding(start = 8.dp, top = 12.dp).semantics { heading() },
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
            items(entries, key = { it.id }) { note ->
                Surface(Modifier.fillMaxWidth().testTag("note-${note.id}"), shape = RoundedCornerShape(24.dp),
                    color = recordContainerColor(note.category, note.colorIndex), contentColor = recordForegroundColor(note.category, note.colorIndex)) {
                    RecordCardContent(note, onArchive, showColors = !note.archived, onSetColor = onSetColor)
                }
            }
        }
    }
}
