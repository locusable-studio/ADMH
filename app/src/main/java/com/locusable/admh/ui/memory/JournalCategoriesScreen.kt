package com.locusable.admh.ui.memory

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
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
internal fun CategorySymbol(category: JournalCategory, modifier: Modifier = Modifier) {
    Icon(painterResource(CategoryIcons.byKey(category.icon).drawable),category.name,
        modifier.size(17.dp),tint=MaterialTheme.colorScheme.primary)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun JournalCategoriesScreen(today: LocalDate, zone: ZoneId, padding: PaddingValues,
    detailId: String?, go: (String) -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val revision by JournalStore.changes.collectAsState()
    var catalog by remember { mutableStateOf<List<JournalCategory>?>(null) }
    var counts by remember { mutableStateOf<Map<String,Int>>(emptyMap()) }
    var selected by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable(selected) { mutableStateOf(false) }
    var managing by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(revision,retry) {
        failed = false
        try {
            val (rows,totals) = SessionStore.readSnapshot(context) { JournalCategories.list(it) to JournalCategories.counts(it) }
            counts = totals
            catalog = rows
            if (rows.none { it.id == selected }) selected = ""
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val categories = catalog.orEmpty()
    val index = categories.indexOfFirst { it.id == selected } + 1
    if (detailId!=null) {
        val category=categories.find { it.id==detailId }
        Column(Modifier.fillMaxSize().padding(padding)) {
            SettingsPageTitle(category?.name ?: appText(R.string.cat_title))
            when {
                failed -> TextButton({ retry++ }) { Text(appText(R.string.cat_retry)) }
                catalog==null -> JournalProgress(true)
                category==null -> JournalMeta(appText(R.string.cat_deleted))
                else -> CategoryEntries(category,zone,false,go,counts[detailId] ?: 0,today)
            }
        }
        return
    }
    Column(Modifier.fillMaxSize().padding(padding)) {
        SettingsPageTitle(appText(R.string.cat_title),actions = {
            IconButton({ searching = !searching; focus.clearFocus() }) {
                if (searching) AppIcon(R.drawable.ic_close,appText(R.string.j_task_close_search))
                else AppIcon(R.drawable.ic_search,appText(if (index==0) R.string.j_task_search else R.string.cat_search))
            }
            IconButton({ managing = true }, enabled=catalog!=null) {
                AppIcon(R.drawable.ic_sliders_horizontal,appText(R.string.cat_management))
            }
            IconButton({ editing = "" }, enabled=catalog!=null) {
                AppIcon(R.drawable.ic_cat_plus,appText(R.string.cat_create))
            }
        })
        if (failed) TextButton({ retry++ }) { Text(appText(R.string.cat_retry)) }
        if (catalog != null) {
            PrimaryScrollableTabRow(selectedTabIndex=index,edgePadding=0.dp,containerColor=MaterialTheme.colorScheme.surface) {
                Tab(selected=index==0,onClick={ selected=""; focus.clearFocus() },text={ Text(appText(R.string.j_todo)) })
                categories.forEach { category ->
                    Tab(selected=selected==category.id,onClick={ selected=category.id; focus.clearFocus() },
                        text={ Text(category.name,maxLines=1,overflow=TextOverflow.Ellipsis) })
                }
            }
            key(selected) {
                if (index==0) JournalTasksScreen(today,zone,searching,go)
                else CategoryEntries(categories[index-1],zone,searching,go,counts[selected] ?: 0)
            }
        }
    }
    if (catalog == null) return
    if (managing) ManageCategories(categories,{ managing=false }) { editing=it; managing=false }
    val edit = editing
    if (edit != null) {
        val old = categories.find { it.id==edit }
        if (edit.isEmpty() || old != null) CategoryEditor(categories,old,{ editing=null }) { rows,id ->
            catalog=rows
            selected=id
            editing=null
            searching=false
        }
    }
}

@Composable
private fun CategoryEntries(category: JournalCategory, zone: ZoneId, searching: Boolean, go: (String) -> Unit,
    count: Int, timeline: LocalDate? = null) {
    val context = LocalContext.current
    val revision by JournalStore.changes.collectAsState()
    var query by rememberSaveable(searching) { mutableStateOf("") }
    val term = query.trim()
    var limit by rememberSaveable(term) { mutableIntStateOf(80) }
    val list = key(term) { rememberLazyListState() }
    var entries by remember(term) { mutableStateOf<List<JournalBlock>?>(null) }
    var pages by remember { mutableStateOf<Map<String,JournalPage>>(emptyMap()) }
    var backfill by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(revision,term,limit,retry) {
        failed=false
        try {
            if (entries==null && term.isNotEmpty()) delay(160)
            val (rows,linked) = SessionStore.readSnapshot(context) { db ->
                JournalStore.blocks(db,category=category.id,query=term,limit=limit+1) to JournalStore.pages(db)
            }
            pages=linked.associateBy { it.id }
            entries=rows
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed=true }
    }
    val countText = pluralStringResource(R.plurals.cat_count,count,count)
    if (searching) {
        val input = remember { FocusRequester() }
        LaunchedEffect(Unit) { input.requestFocus() }
        AppTextField(query,{ query=it.take(300) },Modifier.fillMaxWidth().padding(top=10.dp).focusRequester(input),
            singleLine=true,placeholder={ Text(appText(R.string.cat_search)) })
    } else if (timeline==null) Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable { go("category/"+category.id) }.heightIn(min=48.dp),
            verticalAlignment=Alignment.CenterVertically) {
            CategorySymbol(category)
            JournalMeta(countText,Modifier.padding(horizontal=8.dp))
            Icon(painterResource(R.drawable.ic_chevron),appText(R.string.cat_detail),Modifier.size(16.dp))
        }
        TextButton({ backfill=true }) { Text(appText(R.string.cat_backfill)) }
    }
    val rows = entries
    when {
        failed -> TextButton({ retry++ }) { Text(appText(R.string.cat_retry)) }
        rows == null -> JournalProgress(true)
        rows.isEmpty() && timeline==null -> Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
            AppEmptyState(appText(if (term.isEmpty()) R.string.cat_none_yet else R.string.no_results),
                CategoryIcons.byKey(category.icon).drawable)
        }
        else -> CompositionLocalProvider(LocalSearchQuery provides term) {
            val visible = rows.take(limit)
            val days = remember(visible,zone,timeline) {
                if (timeline==null) emptyMap() else visible.groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }
            }
            LazyColumn(Modifier.fillMaxSize(),state=list,contentPadding=PaddingValues(bottom=24.dp)) {
                if (timeline!=null) {
                    item(key="description") {
                        Row(Modifier.padding(vertical=12.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                            CategorySymbol(category,Modifier.padding(top=3.dp))
                            Text(category.description,style=MaterialTheme.typography.bodyMedium)
                        }
                        HorizontalDivider()
                        Text(appText(R.string.cat_timeline)+" · "+countText,Modifier.padding(top=20.dp),
                            style=MaterialTheme.typography.titleMedium)
                    }
                    if (visible.isEmpty()) item { JournalMeta(appText(R.string.cat_none_yet),Modifier.padding(top=16.dp)) }
                    for ((date,entries) in days) {
                        item(key="day/$date") { JournalDayHeading(date,timeline,false) }
                        items(entries,key={ it.id }) { entry ->
                            val detail = remember(entry,pages) { entry.preview(pages) }
                            val color = MaterialTheme.colorScheme.primary
                            val line = MaterialTheme.colorScheme.outlineVariant
                            val first = entry.id==entries.first().id
                            val last = entry.id==entries.last().id
                            Box(Modifier.drawBehind {
                                val x=6.dp.toPx()
                                val y=21.dp.toPx()
                                drawLine(line,Offset(x,if (first) y else 0f),
                                    Offset(x,if (last) y else size.height),1.dp.toPx())
                                drawCircle(color,3.dp.toPx(),Offset(x,y))
                            }.padding(start=22.dp)) {
                                ContentRow(detail.title.text,formatClock(entry.at,zone),detail.body.text,
                                    entry.parent!=null) { go("block/"+entry.id) }
                            }
                        }
                    }
                } else items(visible,key={ it.id }) { entry ->
                    val detail = remember(entry,pages) { entry.preview(pages) }
                    ContentRow(detail.title.text,formatDayTime(entry.at,true,zone),detail.body.text,
                        entry.parent!=null) { go("block/"+entry.id) }
                }
                if (rows.size>limit) item { LaunchedEffect(limit) { limit+=80 } }
            }
        }
    }
    if (backfill) CategoryBackfill(category) { backfill=false }
}

@Composable
private fun ManageCategories(categories: List<JournalCategory>, close: () -> Unit, edit: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var order by remember(categories) { mutableStateOf(categories) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val changed = order!=categories
    AlertDialog(onDismissRequest=close,title={ Text(appText(R.string.cat_management)) },
        text={ Column(Modifier.verticalScroll(rememberScrollState())) {
            JournalMeta(appText(R.string.j_todo)+" · "+appText(R.string.cat_fixed))
            order.forEachIndexed { index,category ->
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clickable(enabled=!changed && !busy) { edit(category.id) }
                        .heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
                        CategorySymbol(category)
                        Text(category.name,Modifier.weight(1f).padding(horizontal=8.dp))
                        if (!changed) AppIcon(R.drawable.ic_chevron,appText(R.string.cat_edit))
                    }
                    for (direction in listOf(-1,1)) {
                        val next=index+direction
                        IconButton({ order=order.toMutableList().apply { add(next,removeAt(index)) } },
                            enabled=!busy && next in order.indices) {
                            Icon(painterResource(R.drawable.ic_chevron),
                                appText(if (direction<0) R.string.cat_up else R.string.cat_down,category.name),
                                Modifier.rotate(90f*direction))
                        }
                    }
                }
            }
            if (!changed) TextButton({ edit("") }) { Text(appText(R.string.cat_create)) }
            if (failed) JournalMeta(appText(R.string.cat_retry))
        } },
        dismissButton={ if (changed) TextButton(close) { Text(appText(R.string.cat_cancel)) } },
        confirmButton={ TextButton({
            if (!changed) close() else scope.launch {
                busy=true
                try {
                    JournalCategories.reorder(context,categories,order.map { it.id }).apply(context)
                    close()
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { failed=true }
                finally { busy=false }
            }
        },enabled=!busy) { Text(appText(if (changed) R.string.cat_save else R.string.cat_done)) } })
}

@Composable
internal fun JournalCategoryLinks(block: JournalBlock, categories: List<JournalCategory>,
    links: Map<String,String>, go: (String) -> Unit) {
    if (categories.isEmpty()) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var adjusting by remember(block,links,categories) { mutableStateOf(false) }
    val active = links.filterValues { it!="excluded" }.keys
    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        for (category in categories) if (category.id in active) {
            AssistChip(onClick={ go("category/"+category.id) },label={ Text(category.name) },
                leadingIcon={ CategorySymbol(category) })
        }
        IconButton({ adjusting=true }) { AppIcon(R.drawable.ic_cat_tag,appText(R.string.cat_assign)) }
    }
    if (adjusting) {
        var chosen by remember { mutableStateOf(active) }
        var failed by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest={ adjusting=false },title={ Text(appText(R.string.cat_assign)) },
            text={ Column(Modifier.verticalScroll(rememberScrollState())) {
                JournalMeta(appText(R.string.cat_prompt_assign))
                for (category in categories) {
                    val checked=category.id in chosen
                    Row(Modifier.fillMaxWidth().clickable {
                        chosen=if (checked) chosen-category.id else chosen+category.id
                    }.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(checked,null)
                        Text(category.name,Modifier.padding(start=12.dp))
                    }
                }
                if (failed) JournalMeta(appText(R.string.cat_retry))
            } },
            dismissButton={ TextButton({ adjusting=false }) { Text(appText(R.string.cat_cancel)) } },
            confirmButton={ TextButton({ scope.launch {
                busy=true
                try {
                    JournalCategories.adjust(context,categories,block,links,chosen).apply(context)
                    adjusting=false
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { failed=true }
                finally { busy=false }
            } },enabled=!busy && active!=chosen) { Text(appText(R.string.cat_save)) } })
    }
}
