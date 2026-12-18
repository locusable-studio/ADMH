package com.locusable.admh.ui.memory

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.ui.components.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun CategoriesButton(count: Int?, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = CircleShape, color = colors.primaryContainer.copy(alpha = .62f),
        contentColor = colors.primary) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(painterResource(R.drawable.ic_cat_categories), appText(R.string.cat_title), Modifier.size(20.dp))
            if (count != null && count > 0) Surface(shape = CircleShape, color = colors.primary, contentColor = colors.onPrimary) {
                Box(Modifier.defaultMinSize(20.dp, 20.dp).padding(horizontal = 5.dp), contentAlignment = Alignment.Center) {
                    Text(count.toString(), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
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
    val onConflict by rememberUpdatedState(refresh)
    return remember(context,scope,focus,notices) {
        { id,revision,done ->
            focus.clearFocus()
            scope.launch {
                try {
                    JournalStore.toggleTask(context,id,revision,done)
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
    var result by remember(term, completed) { mutableStateOf<TaskPage?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(term, completed, limit, revision, retry) {
        failed = false
        try {
            if (term.isNotEmpty() && result == null) delay(160)
            result = SessionStore.readSnapshot(context) { JournalStore.taskPage(it, completed, term, limit) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }

    val toggle = rememberTaskToggle(notices) { retry++ }
    val page = result
    Column(Modifier.fillMaxSize()) {
        val open = appText(R.string.j_task_open) + (page?.let { "  ${it.open}" } ?: "")
        val done = appText(R.string.j_completed) + (page?.let { "  ${it.completed}" } ?: "")
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            for ((index, label) in listOf(open,done).withIndex()) {
                val active = completed == (index == 1)
                TextButton({ completed = index == 1; focus.clearFocus() },
                    modifier = Modifier.semantics { selected = active }) {
                    Text(label, style = if (active) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelLarge,
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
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
                CategoryList(term, page?.tasks?.size, failed, { retry++ },
                    if (completed) R.string.j_task_finished_empty else R.string.j_task_empty,
                    R.drawable.ic_list_checks, inset) {
                    for ((date, tasks) in groups) {
                        item(key = "day/$date") { JournalDayHeading(date, today) }
                        items(tasks, key = { it.id }) { task ->
                            TaskRow(task, zone, { toggle(task.id,task.revision,task.done) }, { go("block/" + task.id) })
                        }
                    }
                    if (total != null && total > limit) {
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
    val detail = task.eventTitle?.let { previewText(it, term) } ?: listOf(
        formatClock(task.at, zone), previewText(task.description, term)
    ).filter { it.isNotBlank() }.joinToString(" · ")
    Row(Modifier.fillMaxWidth().rowClick(onClick = open)) {
        Checkbox(task.done, { toggle() }, Modifier.semantics {
            contentDescription = appText(if (task.done) R.string.j_task_reopen else R.string.j_task_mark, title)
        })
        Column(Modifier.weight(1f).padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(searchHighlight(title), style = MaterialTheme.typography.titleMedium,
                color = if (task.done) colors.onSurfaceVariant else colors.onSurface,
                textDecoration = if (task.done) TextDecoration.LineThrough else null)
            Text(searchHighlight(detail), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                maxLines = if (term.isNotEmpty() && detail.contains(term, true)) 2 else 1,
                overflow = TextOverflow.Ellipsis)
            task.matchExcerpt?.let {
                Text(searchHighlight(previewText(it, term)), style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
