package com.locusable.admh.ui.memory

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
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
internal fun CategorySymbol(category: JournalCategory, open: (JournalCategory) -> Unit) {
    Icon(painterResource(CategoryIcons.byKey(category.icon).drawable), category.name,
        Modifier.background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = .48f), AppShapes.control)
            .rowClick(label = category.name) { open(category) }.padding(horizontal = 10.dp, vertical = 5.dp).size(17.dp),
        tint = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun JournalCategoriesScreen(today: LocalDate, zone: ZoneId, padding: PaddingValues,
    go: (String) -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val revision by JournalStore.changes.collectAsState()
    val tabStates = rememberSaveableStateHolder()
    var catalog by remember { mutableStateOf<List<JournalCategory>?>(null) }
    var selected by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var terms by rememberSaveable { mutableStateOf(mapOf<String,String>()) }
    var managing by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(revision, retry) {
        failed = false
        try {
            val rows = SessionStore.read(context) { JournalCategories.list(it) }
            catalog = rows
            if (rows.none { it.id == selected }) selected = ""
            if (editing?.isNotEmpty() == true && rows.none { it.id == editing }) editing = null
            if (rows.isEmpty()) managing = false
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }

    val categories = catalog.orEmpty()
    val index = categories.indexOfFirst { it.id == selected } + 1
    val query = if (searching) terms[selected].orEmpty() else null
    fun closeSearch() {
        focus.clearFocus()
        searching = false
        terms = emptyMap()
    }
    BackHandler(query != null) { closeSearch() }
    Column(Modifier.fillMaxSize().padding(padding)) {
        if (query == null) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val title = appText(if (catalog?.isEmpty() == true) R.string.j_todo else R.string.cat_title)
                val manage = appText(R.string.cat_manage)
                val measurer = rememberTextMeasurer()
                val titleWidth = measurer.measure(title, MaterialTheme.typography.headlineSmall).size.width
                val manageWidth = measurer.measure(manage, MaterialTheme.typography.labelLarge).size.width
                val compact = categories.isNotEmpty() &&
                    maxWidth < with(LocalDensity.current) { (titleWidth + manageWidth).toDp() } + 48.dp * 3 + 32.dp
                SettingsPageTitle(title, actions = {
                    IconButton({ searching = true }) {
                        AppIcon(R.drawable.ic_search, appText(if (index == 0) R.string.j_task_search else R.string.cat_search))
                    }
                    if (compact) {
                        IconButton({ managing = true }) { AppIcon(R.drawable.ic_sliders_horizontal, manage) }
                    } else {
                        IconButton({ editing = "" }, enabled = catalog != null) {
                            AppIcon(R.drawable.ic_cat_plus, appText(R.string.cat_create))
                        }
                        if (categories.isNotEmpty()) TextButton({ managing = true }) { Text(manage) }
                    }
                })
            }
        } else {
            Row(Modifier.fillMaxWidth().heightIn(min = 58.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(::closeSearch) { AppIcon(R.drawable.ic_back, appText(R.string.j_task_close_search)) }
                val hint = if (index == 0) R.string.j_task_hint else R.string.cat_search
                JournalSearchField(query, appText(hint), Modifier.weight(1f)) { terms = terms + (selected to it) }
            }
        }
        if (failed) CategoryRetry { retry++ }
        if (catalog == null) {
            if (!failed) JournalProgress(true)
            return@Column
        }
        if (categories.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            CategoryTabs(categories, index) { id ->
                focus.clearFocus()
                selected = id
            }
        }
        tabStates.SaveableStateProvider("category/$selected") {
            val term = query.orEmpty().trim()
            if (index == 0) JournalTasksScreen(today, zone, term, go)
            else CategoryEntries(categories[index - 1], today, zone, term, go)
        }
    }
    if (catalog == null) return
    val edit = editing
    if (edit != null) {
        val old = categories.find { it.id == edit }
        if (edit.isEmpty() || old != null) {
            CategoryEditor(old, close = { editing = null }) { rows, id ->
                catalog = rows
                if (old == null) {
                    selected = id
                    managing = false
                }
                editing = null
            }
        }
    } else if (managing) {
        tabStates.SaveableStateProvider("management") {
            ManageCategories(categories, close = { managing = false }, edit = { editing = it })
        }
    }
}

@Composable
private fun CategoryTabs(categories: List<JournalCategory>, selectedIndex: Int, onSelect: (String) -> Unit) {
    val tasks = appText(R.string.j_todo)
    val labels = remember(tasks, categories) { listOf(tasks) + categories.map { it.name } }
    AppSectionTabs(labels, selectedIndex, overflow = {
        val index = selectedIndex - 1
        val current = categories.getOrNull(index)
        val single = categories.singleOrNull()
        val displayed = current ?: single
        val colors = MaterialTheme.colorScheme
        val focus = LocalFocusManager.current
        var choosing by rememberSaveable { mutableStateOf(false) }
        val choose = appText(R.string.cat_choose)
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.choiceFeedback(current == null, true, Role.Tab) { onSelect("") }
                .defaultMinSize(minWidth = 88.dp, minHeight = 48.dp).padding(horizontal = 20.dp, vertical = 9.dp),
                contentAlignment = Alignment.Center) {
                Text(tasks, style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (current == null) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (current == null) colors.onPrimaryContainer else colors.onSurface)
            }
            Row(Modifier.weight(1f).choiceFeedback(current != null, true, Role.Tab) {
                focus.clearFocus()
                if (single != null) onSelect(single.id) else choosing = true
            }.heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                val tint = if (current != null) colors.onPrimaryContainer else colors.onSurface
                if (displayed != null) Icon(painterResource(CategoryIcons.byKey(displayed.icon).drawable),
                    null, Modifier.size(18.dp), tint = tint)
                Text(displayed?.name ?: choose, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (current != null) FontWeight.SemiBold else FontWeight.Normal,
                    color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (single == null) Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp).rotate(90f), tint = tint)
            }
        }
        if (choosing) AppDialog(choose, { choosing = false }, text = {
            LazyColumn(Modifier.selectableGroup(), state = rememberLazyListState(index.coerceAtLeast(0)),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(categories, key = { it.id }) { category ->
                    AppChoiceRow(category.name, category.id == current?.id, CategoryIcons.byKey(category.icon).drawable) {
                        choosing = false
                        onSelect(category.id)
                    }
                }
            }
        }, confirmButton = {
            TextButton({ choosing = false }) { Text(appText(R.string.cat_cancel)) }
        })
    }) { next -> onSelect(categories.getOrNull(next - 1)?.id.orEmpty()) }
}

@Composable
private fun CategoryEntries(category: JournalCategory, today: LocalDate, zone: ZoneId, term: String, go: (String) -> Unit) {
    val context = LocalContext.current
    val revision by JournalStore.changes.collectAsState()
    var limit by rememberSaveable(term) { mutableIntStateOf(80) }
    var entries by remember { mutableStateOf<List<JournalBlock>?>(null) }
    var shownTerm by remember { mutableStateOf(term) }
    var facts by remember { mutableStateOf<Map<String,String>>(emptyMap()) }
    var pages by remember { mutableStateOf<Map<String, JournalPage>>(emptyMap()) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(category.id, revision, term, limit, retry) {
        failed = false
        try {
            if (term != shownTerm && term.isNotEmpty()) delay(160)
            val (rows, linked, matched) = SessionStore.readSnapshot(context) { db ->
                val batch = JournalStore.blocks(db, category = category.id, query = term, limit = limit + 1,
                    latestPerSubject = true)
                Triple(batch,db.namesForBlocks(batch.map { it.id }).values.flatten().associateBy { it.id },
                    JournalFacts.matches(db,batch,term))
            }
            shownTerm = term
            facts = matched
            pages = linked
            entries = rows
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val rows = entries
    CategoryList(shownTerm, rows?.size, failed, { retry++ },
        R.string.cat_none_yet, CategoryIcons.byKey(category.icon).drawable) {
        if (rows == null) return@CategoryList
        items(rows.take(limit), key = { it.id }) { entry ->
            val detail = remember(entry, pages) { entry.preview(pages) }
            val time = entry.categoryTime(today,zone)
            JournalPreviewRow(detail.title.text, if (shownTerm.isEmpty()) time else appText(R.string.cat_match_time,time),
                detail.excerpt(shownTerm, facts[entry.id])) {
                go("block/${entry.id}?category=${category.id}")
            }
        }
        if (shownTerm == term && rows.size > limit) item { LaunchedEffect(limit) { limit += 80 } }
    }
}

@Composable
private fun CategoryRetry(retry: () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        JournalMeta(appText(R.string.j_failed))
        AppRetryButton(retry)
    }
}

@Composable
internal fun CategoryList(
    term: String, itemCount: Int?, failed: Boolean, retry: () -> Unit,
    emptyLabel: Int, emptyIcon: Int, bottomInset: Dp = 16.dp,
    content: LazyListScope.() -> Unit,
) {
    val list = key(term) { rememberLazyListState() }
    val dragging by list.interactionSource.collectIsDraggedAsState()
    val focus = LocalFocusManager.current
    LaunchedEffect(dragging) { if (dragging) focus.clearFocus() }
    Column(Modifier.fillMaxSize()) {
        JournalProgress(itemCount == null && !failed)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            when {
                failed -> CategoryRetry(retry)
                itemCount == null -> Unit
                itemCount == 0 -> AppEmptyState(appText(if (term.isEmpty()) emptyLabel else R.string.no_results),
                    if (term.isEmpty()) emptyIcon else R.drawable.ic_search)
                else -> CompositionLocalProvider(LocalSearchQuery provides term) {
                    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = bottomInset),
                        content = content)
                }
            }
        }
    }
}

private fun JournalBlock.categoryTime(today: LocalDate, zone: ZoneId): String {
    val date = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    return formatSelectedDay(date, today) + " · " + formatClock(at, zone)
}

@Composable
internal fun JournalHistoryRow(
    entry: JournalBlock, today: LocalDate, zone: ZoneId, current: Boolean, first: Boolean, last: Boolean,
    relation: Int?, sourceCount: Int, openSources: () -> Unit, body: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val time = entry.categoryTime(today, zone)
    val dot = if (current) colors.primary else colors.outline
    val action = if (sourceCount == 0) Modifier else Modifier.rowClick(
        label = pluralStringResource(R.plurals.j_transcript_count, sourceCount, sourceCount), onClick = openSources)
    Column(action.fillMaxWidth().drawBehind {
        val x = 7.dp.toPx()
        val y = 12.dp.toPx() + 10.sp.toPx()
        drawLine(colors.outlineVariant, Offset(x, if (first) y else 0f),
            Offset(x, if (last) y else size.height), 1.dp.toPx())
        drawCircle(dot, (if (current) 4.dp else 3.dp).toPx(), Offset(x, y))
    }.heightIn(min = 48.dp).padding(start = 23.dp, top = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
            val meta = listOfNotNull(time,if (current) appText(R.string.cat_current) else null,
                relation?.let { appText(it) }).joinToString(" · ")
            Text(meta,Modifier.weight(1f),style = if (current) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodySmall,
                lineHeight = 20.sp, color = if (current) colors.primary else colors.onSurfaceVariant)
            if (sourceCount > 0) Icon(painterResource(R.drawable.ic_chevron),null,Modifier.size(16.dp),
                tint = colors.onSurfaceVariant)
        }
        body()
    }
}

@Composable
private fun ManageCategories(categories: List<JournalCategory>, close: () -> Unit, edit: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun move(index: Int, next: Int) {
        if (busy || next !in categories.indices) return
        busy = true
        failed = false
        val order = categories.toMutableList().apply { add(next,removeAt(index)) }
        scope.launch {
            try {
                JournalCategories.reorder(context, categories, order.map { it.id }).apply(context)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
            finally { busy = false }
        }
    }

    AppDialog(appText(R.string.cat_management), close, dismissible = !busy, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            categories.forEachIndexed { index, category ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).rowClick(enabled = !busy, label = appText(R.string.cat_edit)) {
                        edit(category.id)
                    }.heightIn(min = 56.dp).padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(painterResource(CategoryIcons.byKey(category.icon).drawable), null,
                            Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(category.name, style = MaterialTheme.typography.titleMedium)
                            Text(category.description, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (categories.size > 1) {
                        for (direction in listOf(-1, 1)) {
                            val next = index + direction
                            IconButton({ move(index,next) },
                                enabled = !busy && next in categories.indices) {
                                val label = if (direction < 0) R.string.cat_up else R.string.cat_down
                                Icon(painterResource(R.drawable.ic_chevron), appText(label, category.name),
                                    Modifier.rotate(90f * direction))
                            }
                        }
                    }
                }
            }
            if (failed) Text(appText(R.string.cat_retry), color = MaterialTheme.colorScheme.error)
        }
    }, dismissButton = {
        TextButton({ edit("") }, enabled = !busy) { Text(appText(R.string.cat_create)) }
    }, confirmButton = {
        TextButton(close, enabled = !busy) { Text(appText(R.string.cat_done)) }
    })
}
