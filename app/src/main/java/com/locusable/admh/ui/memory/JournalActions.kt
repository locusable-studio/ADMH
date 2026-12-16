package com.locusable.admh.ui.memory

import android.database.sqlite.SQLiteConstraintException
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.*
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.components.*
import com.locusable.admh.ui.settings.SettingsRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal sealed class ActionTarget(val label: String, val editLabel: Int, val deleteLabel: Int, val warning: Int) {
    class Entry(val row: JournalBlock) : ActionTarget(row.title, R.string.j_edit_entry,
        R.string.j_remove_entry_title, R.string.j_delete_entry_hint)
    class Page(val row: JournalPage) : ActionTarget(row.name, R.string.j_rename_page,
        R.string.j_remove_page_title, R.string.j_delete_page_hint)
    class Source(val row: MemorySegment) : ActionTarget(row.text, R.string.j_correct_source,
        R.string.j_remove_source_title, R.string.j_delete_source_hint)
}

@Composable
internal fun MoreActions(onClick: () -> Unit) {
    IconButton(onClick) { AppIcon(R.drawable.ic_journal_more, appText(R.string.j_more)) }
}

private enum class Action { Menu, Edit, Delete, Merge }

@Composable
internal fun JournalActions(target: ActionTarget, pages: List<JournalPage>, close: (removed: Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var action by remember { mutableStateOf(Action.Menu) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var destination by remember { mutableStateOf<JournalPage?>(null) }
    var filter by remember { mutableStateOf("") }
    val entry = (target as? ActionTarget.Entry)?.row
    val page = (target as? ActionTarget.Page)?.row
    var title by remember { mutableStateOf(target.label) }
    var body by remember { mutableStateOf(entry?.body.orEmpty()) }
    var value by remember { mutableStateOf(entry?.value.orEmpty()) }
    var unit by remember { mutableStateOf(entry?.unit.orEmpty()) }
    val draft = EntryDraft(title.trim(), body.trim(), entry?.kind ?: "note", value = value.trim(), unit = unit.trim())
    val duplicate = page != null && pages.any { it.id != page.id && it.name.equals(title.trim(), true) }
    val valid = when (action) {
        Action.Edit -> title.isNotBlank() && when (target) {
            is ActionTarget.Page -> !duplicate && title.trim() != page?.name && title.trim().length <= 80 &&
                title.none { it == '[' || it == ']' || it.isISOControl() }
            is ActionTarget.Source -> title.trim() != target.row.text
            is ActionTarget.Entry -> draft.validDetails() && draft.title.length <= 4000 && draft.body.length <= 4000 &&
                with(target.row) { draft.title != this.title || draft.body != this.body || draft.value != this.value || draft.unit != this.unit }
        }
        Action.Merge -> destination != null
        Action.Delete -> true
        Action.Menu -> false
    }
    fun save() {
        if (!valid || saving) return
        saving = true
        error = null
        scope.launch {
            try {
                val deleting = action == Action.Delete
                when (target) {
                    is ActionTarget.Entry -> if (deleting) JournalStore.deleteEntry(context, target.row)
                        else JournalStore.editEntry(context, target.row, draft)
                    is ActionTarget.Page -> if (action == Action.Edit) JournalStore.renamePage(context, target.row, title.trim())
                        else JournalStore.removePage(context, target.row, destination)
                    is ActionTarget.Source -> JournalStore.changeSource(context, target.row, if (deleting) null else title.trim())
                }
                close(deleting || action == Action.Merge)
            } catch (e: CancellationException) { throw e }
            catch (_: SQLiteConstraintException) { error = if (page != null && action == Action.Edit) R.string.j_duplicate_page else R.string.save_failed }
            catch (_: IllegalStateException) { error = R.string.j_update_conflict }
            catch (_: Exception) { error = R.string.save_failed }
            finally { saving = false }
        }
    }
    val heading = when (action) {
        Action.Menu -> R.string.j_more
        Action.Edit -> target.editLabel
        Action.Delete -> target.deleteLabel
        Action.Merge -> if (destination == null) R.string.j_merge_to else R.string.j_merge_page
    }
    AppDialog(appText(heading), { if (!saving) close(false) }, dismissible = !saving, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (action) {
                Action.Menu -> {
                    Text(target.label.displayJournalText(), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    SettingsRow(appText(target.editLabel), navigates = false) { action = Action.Edit }
                    if (page != null && pages.any { it.id != page.id }) {
                        SettingsRow(appText(R.string.j_merge_page), navigates = false) { action = Action.Merge }
                    }
                    SettingsRow(appText(R.string.delete), titleColor = MaterialTheme.colorScheme.error,
                        navigates = false) { action = Action.Delete }
                }
                Action.Delete -> {
                    Text(target.label.displayJournalText(), maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(appText(target.warning))
                }
                Action.Merge -> {
                    val selected = destination
                    if (selected != null) Text(appText(R.string.j_merge_hint, target.label, selected.name))
                    else {
                        AppTextField(filter, { filter = it }, Modifier.fillMaxWidth(), singleLine = true,
                            placeholder = { Text(appText(R.string.j_page_search)) })
                        val matches = pages.filter { it.id != page?.id && it.name.contains(filter.trim(), true) }
                        if (matches.isEmpty()) Text(appText(R.string.no_results))
                        LazyColumn(Modifier.heightIn(max = 320.dp)) {
                            items(matches, key = { it.id }) { row ->
                                SettingsRow(row.name, appText(R.string.j_count, row.count)) { destination = row }
                            }
                        }
                    }
                }
                Action.Edit -> Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (target is ActionTarget.Source) Text(appText(R.string.j_correct_hint))
                    else Caption(appText(if (page != null) R.string.j_page_name else R.string.j_entry_title))
                    AppTextField(title, { title = it }, Modifier.fillMaxWidth(), enabled = !saving,
                        singleLine = page != null, maxLines = if (page != null) 1 else if (entry != null) 4 else 10)
                    if (duplicate) Text(appText(R.string.j_duplicate_page), color = MaterialTheme.colorScheme.error)
                    if (entry != null) {
                        Caption(appText(R.string.j_entry_body))
                        AppTextField(body, { body = it }, Modifier.fillMaxWidth(), enabled = !saving, minLines = 2, maxLines = 6)
                        if (entry.value.isNotEmpty()) {
                            Caption(appText(R.string.j_entry_value))
                            AppTextField(value, { value = it }, Modifier.fillMaxWidth(), enabled = !saving, singleLine = true)
                            if (entry.unit.isNotEmpty()) {
                                Caption(appText(R.string.j_entry_unit))
                                AppTextField(unit, { unit = it }, Modifier.fillMaxWidth(), enabled = !saving, singleLine = true)
                            }
                            if (!draft.validDetails()) Text(appText(R.string.j_entry_invalid), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            error?.let { Text(appText(it), color = MaterialTheme.colorScheme.error) }
        }
    }, dismissButton = {
        TextButton({ close(false) }, enabled = !saving) { Text(appText(R.string.cancel)) }
    }, confirmButton = {
        if (action != Action.Menu && (action != Action.Merge || destination != null)) {
            val deleting = action == Action.Delete
            Button(::save, enabled = valid && !saving, colors = ButtonDefaults.buttonColors(
                containerColor = if (deleting) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)) {
                Text(appText(if (deleting) R.string.delete else if (action == Action.Merge) R.string.j_merge else R.string.save))
            }
        }
    })
}
