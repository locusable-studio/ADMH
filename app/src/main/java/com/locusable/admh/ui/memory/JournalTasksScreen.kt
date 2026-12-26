package com.locusable.admh.ui.memory

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.activity.compose.BackHandler
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.ui.components.*
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.settings.SettingsPageTitle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun JournalTasksPage(today: LocalDate, zone: ZoneId, padding: PaddingValues, go: (String) -> Unit) {
    val focus = LocalFocusManager.current
    var searching by rememberSaveable { mutableStateOf(false) }
    var term by rememberSaveable { mutableStateOf("") }
    fun closeSearch() {
        focus.clearFocus()
        searching = false
        term = ""
    }
    BackHandler(searching) { closeSearch() }
    Column(Modifier.fillMaxSize().padding(padding)) {
        if (searching) {
            Row(Modifier.fillMaxWidth().heightIn(min = 58.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(::closeSearch) { AppIcon(R.drawable.ic_back, appText(R.string.j_task_close_search)) }
                JournalSearchField(term, appText(R.string.j_task_hint), Modifier.weight(1f)) { term = it }
            }
        } else {
            SettingsPageTitle(appText(R.string.j_todo), actions = {
                IconButton({ searching = true }) { AppIcon(R.drawable.ic_search, appText(R.string.j_task_search)) }
            })
        }
        JournalTasksScreen(today, zone, term.trim(), go)
    }
}

private const val batchSize = 80

internal typealias TaskToggle = (String,Int,Boolean) -> Unit
internal val LocalTaskToggle = staticCompositionLocalOf<TaskToggle?> { null }

@Composable
internal fun rememberTaskToggle(notices: SnackbarHostState, refresh: () -> Unit): TaskToggle {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val pending = remember { mutableSetOf<String>() }
    val onConflict by rememberUpdatedState(refresh)
    return remember(context,scope,focus,notices) {
        toggle@{ id,revision,done ->
            if (!pending.add(id)) return@toggle
            focus.clearFocus()
            scope.launch {
                try {
                    try { JournalStore.toggleTask(context,id,revision,done) }
                    finally { pending.remove(id) }
                    notices.currentSnackbarData?.dismiss()
                    val label = if (done) R.string.j_task_reopened else R.string.j_completed
                    if (notices.showSnackbar(appText(label),appText(R.string.j_task_undo),
                            duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                        JournalStore.toggleTask(context,id,revision + 1,!done)
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    onConflict()
                    notices.currentSnackbarData?.dismiss()
                    notices.showSnackbar(appText(if (e is IllegalStateException) R.string.j_conflict else R.string.save_failed))
                }
            }
            Unit
        }
    }
}

@Composable
internal fun JournalTasksScreen(today: LocalDate, zone: ZoneId, term: String, go: (String) -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val notices = remember { SnackbarHostState() }
    var completed by rememberSaveable { mutableStateOf(false) }
    var limit by rememberSaveable(term, completed) { mutableIntStateOf(batchSize) }
    val revision by JournalStore.changes.collectAsState()
    var result by remember(completed) { mutableStateOf<TaskPage?>(null) }
    var shownTerm by remember(completed) { mutableStateOf(term) }
    var counts by remember { mutableStateOf<Pair<Int,Int>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(term, completed, limit, revision, retry) {
        failed = false
        try {
            if (term.isNotEmpty() && term != shownTerm) delay(160)
            val ready = SessionStore.readSnapshot(context) { JournalStore.taskPage(it, completed, term, limit) }
            counts = ready.open to ready.completed
            shownTerm = term
            result = ready
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }

    val toggle = rememberTaskToggle(notices) { retry++ }
    val page = result
    Column(Modifier.fillMaxSize()) {
        if (!LocalCompactIme.current) {
            val open = appText(R.string.j_task_open) + (counts?.let { "  ${it.first}" } ?: "")
            val done = appText(R.string.j_completed) + (counts?.let { "  ${it.second}" } ?: "")
            PrimaryTabRow(selectedTabIndex = if (completed) 1 else 0,
                containerColor = MaterialTheme.colorScheme.surface, divider = {}) {
                for ((index, label) in listOf(open, done).withIndex()) {
                    val active = completed == (index == 1)
                    Tab(selected = active, onClick = { completed = index == 1; focus.clearFocus() },
                        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant) {
                        Text(label, Modifier.padding(vertical = 14.dp), style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            val inset = if (notices.currentSnackbarData == null) 16.dp else 84.dp
            val groups = remember(page, zone) {
                page?.tasks.orEmpty().groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }
            }
            val total = if (completed) page?.completed else page?.open
            key(completed) {
                CategoryList(shownTerm, page?.tasks?.size, failed, { retry++ },
                    if (completed) R.string.j_task_finished_empty else R.string.j_task_empty,
                    R.drawable.ic_list_checks, inset) {
                    for ((date, tasks) in groups) {
                        item(key = "day/$date") { JournalDayHeading(date, today) }
                        items(tasks, key = { it.id }) { task ->
                            TaskRow(task, zone, { toggle(task.id,task.revision,task.done) }, { go("block/" + task.id) })
                        }
                    }
                    if (term == shownTerm && total != null && total > limit) {
                        item { LaunchedEffect(limit) { limit += batchSize } }
                    }
                }
            }
            SnackbarHost(notices, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun JournalDayHeading(date: LocalDate, today: LocalDate) {
    val formatted = formatSelectedDay(date, today)
    val title = when (date) {
        today -> appText(R.string.j_task_today, formatted)
        today.minusDays(1) -> appText(R.string.j_task_yesterday, formatted)
        else -> formatted
    }
    Text(title, Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun TaskRow(task: JournalTask, zone: ZoneId, toggle: () -> Unit, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val title = task.title
    val term = LocalSearchQuery.current
    val detail = previewText(task.eventTitle ?: task.description, term)
    Row(Modifier.fillMaxWidth().rowClick(onClick = open)) {
        Checkbox(task.done, { toggle() }, Modifier.semantics {
            contentDescription = appText(if (task.done) R.string.j_task_reopen else R.string.j_task_mark, title)
        })
        Column(Modifier.weight(1f).padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(searchHighlight(title), Modifier.weight(1f).alignByBaseline(), style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium, color = if (task.done) colors.onSurfaceVariant else colors.onSurface,
                    textDecoration = if (task.done) TextDecoration.LineThrough else null)
                JournalListMeta(formatClock(task.at, zone), Modifier.alignByBaseline())
            }
            if (detail.isNotBlank()) Text(searchHighlight(detail), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                maxLines = if (term.isNotEmpty() && detail.contains(term, true)) 2 else 1,
                overflow = TextOverflow.Ellipsis)
            task.matchExcerpt?.let {
                Text(searchHighlight(previewText(it, term)), style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
