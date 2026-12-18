package com.locusable.admh.ui.memory

import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.components.*
import com.locusable.admh.ui.settings.SettingsPageTitle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun AllTasksButton(count: Int?, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = CircleShape, color = colors.primaryContainer.copy(alpha = .62f),
        contentColor = colors.primary) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(painterResource(R.drawable.ic_list_checks), null, Modifier.size(17.dp))
            Text(appText(R.string.j_all_tasks), style = MaterialTheme.typography.labelLarge)
            if (count != null) Surface(shape = CircleShape, color = colors.primary, contentColor = colors.onPrimary) {
                Box(Modifier.defaultMinSize(20.dp, 20.dp).padding(horizontal = 5.dp), contentAlignment = Alignment.Center) {
                    Text(count.toString(), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

private const val batchSize = 80

@Composable
internal fun JournalTasksScreen(today: LocalDate, zone: ZoneId, padding: PaddingValues, go: (String) -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val notices = remember { SnackbarHostState() }
    var completed by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val term = query.trim()
    var limit by rememberSaveable(term, completed) { mutableIntStateOf(batchSize) }
    val list = key(term, completed) { rememberLazyListState() }
    val dragging by list.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragging) { if (dragging) focus.clearFocus() }

    val revision by JournalStore.changes.collectAsState()
    var result by remember(term, completed) { mutableStateOf<TaskPage?>(null) }
    var failed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(term, completed, limit, revision, retry) {
        loading = true
        failed = false
        try {
            if (term.isNotEmpty() && result == null) delay(160)
            result = SessionStore.readSnapshot(context) { JournalStore.taskPage(it, completed, term, limit) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }

    fun toggle(task: JournalTask) {
        focus.clearFocus()
        scope.launch {
            try {
                JournalStore.toggleTask(context, task.id, task.revision, task.done)
                notices.currentSnackbarData?.dismiss()
                val label = if (task.done) R.string.j_task_reopened else R.string.j_completed
                if (notices.showSnackbar(appText(label), appText(R.string.j_task_undo),
                        duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                    JournalStore.toggleTask(context, task.id, task.revision + 1, !task.done)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                retry++
                notices.currentSnackbarData?.dismiss()
                notices.showSnackbar(appText(if (e is IllegalStateException) R.string.j_conflict else R.string.save_failed))
            }
        }
    }

    val page = result
    Column(Modifier.fillMaxSize().padding(padding)) {
        SettingsPageTitle(appText(R.string.j_todo), secondary = true, actions = {
            IconButton({
                searching = !searching
                query = ""
                focus.clearFocus()
            }) {
                if (searching) AppIcon(R.drawable.ic_close, appText(R.string.j_task_close_search))
                else AppIcon(R.drawable.ic_search, appText(R.string.j_task_search))
            }
        })
        PrimaryTabRow(selectedTabIndex = if (completed) 1 else 0, containerColor = MaterialTheme.colorScheme.surface) {
            for (done in listOf(false, true)) {
                val label = appText(if (done) R.string.j_completed else R.string.j_task_open)
                val count = if (done) page?.completed else page?.open
                Tab(selected = completed == done, onClick = { completed = done; focus.clearFocus() },
                    unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant, text = {
                    Text(if (count == null) label else "$label  $count")
                })
            }
        }
        if (searching) {
            val input = remember { FocusRequester() }
            LaunchedEffect(Unit) { if (query.isEmpty()) input.requestFocus() }
            AppTextField(query, { query = it.take(300) },
                Modifier.fillMaxWidth().padding(top = 10.dp).focusRequester(input), singleLine = true,
                placeholder = { Text(appText(R.string.j_task_hint)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton({ query = ""; input.requestFocus() }) {
                        AppIcon(R.drawable.ic_close, appText(R.string.j_close_search))
                    } else AppIcon(R.drawable.ic_search)
                })
        }
        JournalProgress(loading)
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when {
                failed -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    JournalMeta(appText(R.string.j_failed))
                    TextButton({ retry++ }) { Text(appText(R.string.retry_action)) }
                }
                page == null -> Unit
                page.tasks.isEmpty() -> Column(Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    val label = when {
                        term.isNotEmpty() -> R.string.no_results
                        completed -> R.string.j_task_finished_empty
                        else -> R.string.j_task_empty
                    }
                    AppEmptyState(appText(label), if (term.isEmpty()) R.drawable.ic_list_checks else R.drawable.ic_search)
                    if (term.isNotEmpty()) TextButton({ query = "" }) { Text(appText(R.string.j_close_search)) }
                }
                else -> CompositionLocalProvider(LocalSearchQuery provides term) {
                    val groups = remember(page, zone) {
                        page.tasks.groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }
                    }
                    val total = if (completed) page.completed else page.open
                    val inset = if (notices.currentSnackbarData == null) 16.dp else 84.dp
                    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = inset)) {
                        for ((date, tasks) in groups) {
                            item(key = "day/$date") { TaskDay(date, today, date == groups.keys.first()) }
                            items(tasks, key = { it.id }) { task ->
                                if (task.id == page.tasks.last().id && total > limit) {
                                    LaunchedEffect(page) { limit = page.tasks.size + batchSize }
                                }
                                TaskRow(task, zone, { toggle(task) }, { go("block/" + task.id) })
                            }
                        }
                    }
                }
            }
            SnackbarHost(notices, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun TaskDay(date: LocalDate, today: LocalDate, first: Boolean) {
    val formatted = formatSelectedDay(date, today)
    val title = when (date) {
        today -> appText(R.string.j_task_today, formatted)
        today.minusDays(1) -> appText(R.string.j_task_yesterday, formatted)
        else -> formatted
    }
    Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (first) JournalMeta(appText(R.string.j_task_date))
    }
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
                color = if (task.done) colors.onSurfaceVariant else colors.primary,
                textDecoration = if (task.done) TextDecoration.LineThrough else null)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(painterResource(if (task.eventTitle == null) R.drawable.ic_clock_3 else R.drawable.ic_notebook_text),
                    null, Modifier.size(15.dp), tint = colors.onSurfaceVariant)
                Text(searchHighlight(detail), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    maxLines = if (term.isNotEmpty() && detail.contains(term, true)) 2 else 1,
                    overflow = TextOverflow.Ellipsis)
            }
            task.matchExcerpt?.let {
                Text(searchHighlight(previewText(it, term)), style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(painterResource(R.drawable.ic_chevron), null,
            Modifier.align(Alignment.CenterVertically).padding(start = 8.dp).size(16.dp), tint = colors.onSurfaceVariant)
    }
}
