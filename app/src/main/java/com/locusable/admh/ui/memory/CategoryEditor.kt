package com.locusable.admh.ui.memory

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.application.memory.CategoryAgent
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.components.AppTextField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CategoryEditor(categories: List<JournalCategory>, old: JournalCategory?, close: () -> Unit,
    saved: (List<JournalCategory>,String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val expected = remember { categories }
    val original = remember { old }
    var name by rememberSaveable { mutableStateOf(original?.name.orEmpty()) }
    var description by rememberSaveable { mutableStateOf(original?.description.orEmpty()) }
    var icon by rememberSaveable { mutableStateOf(original?.icon) }
    val selected = icon ?: remember(name,description) { CategoryIcons.suggest(name,description).key }
    var busy by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var error by remember { mutableIntStateOf(0) }
    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy=true
        error=0
        scope.launch {
            try { action() } catch (e: CancellationException) { throw e }
            catch (_: IllegalArgumentException) { error=R.string.cat_required }
            catch (_: Exception) { error=R.string.cat_retry }
            finally { busy=false }
        }
    }
    if (deleting && original!=null) {
        AlertDialog(onDismissRequest={ deleting=false },title={ Text(appText(R.string.cat_delete_named,original.name)) },
            text={ Column {
                Text(appText(R.string.cat_keep_entries))
                if (error!=0) Text(appText(error),color=MaterialTheme.colorScheme.error)
            } },
            dismissButton={ TextButton({ deleting=false }) { Text(appText(R.string.cat_cancel)) } },
            confirmButton={ TextButton({ run {
                JournalCategories.delete(context,expected,original).apply(context)
                close()
            } },enabled=!busy) { Text(appText(R.string.cat_delete),color=MaterialTheme.colorScheme.error) } })
        return
    }
    AlertDialog(onDismissRequest=close,
        title={ Text(appText(if (original==null) R.string.cat_create else R.string.cat_edit)) },
        text={ Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            JournalMeta(appText(R.string.cat_description))
            AppTextField(description,{ description=it.take(500) },Modifier.fillMaxWidth(),enabled=!busy,
                minLines=2,maxLines=5,placeholder={ Text(appText(R.string.cat_hint)) })
            TextButton({ run {
                if (!AiSettings.load(context).verified) error=R.string.cat_ai_unavailable
                else {
                    val (title,key) = CategoryAgent.suggest(context,description)
                    name=title
                    icon=key
                }
            } },enabled=!busy && description.isNotBlank()) { Text(appText(R.string.cat_auto)) }
            JournalMeta(appText(R.string.cat_name))
            AppTextField(name,{ name=it.take(40) },Modifier.fillMaxWidth(),enabled=!busy,singleLine=true)
            JournalMeta(appText(R.string.cat_icon)+" · "+appText(CategoryIcons.byKey(selected).label))
            for (line in CategoryIcons.all.chunked(4)) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                    for (symbol in line) {
                        FilledTonalIconToggleButton(checked=selected==symbol.key,onCheckedChange={ icon=symbol.key },
                            enabled=!busy,colors=IconButtonDefaults.filledTonalIconToggleButtonColors(
                                checkedContainerColor=MaterialTheme.colorScheme.primary,
                                checkedContentColor=MaterialTheme.colorScheme.onPrimary)) {
                            AppIcon(symbol.drawable,appText(symbol.label))
                        }
                    }
                }
            }
            if (original!=null) TextButton({ error=0; deleting=true },enabled=!busy) {
                Text(appText(R.string.cat_delete),color=MaterialTheme.colorScheme.error)
            }
        } },
        dismissButton={ TextButton(close) { Text(appText(R.string.cat_cancel)) } },
        confirmButton={ Column(horizontalAlignment=Alignment.End) {
            if (error!=0) Text(appText(error),color=MaterialTheme.colorScheme.error)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton({ run {
                JournalCategories.save(context,expected,original,name,description,selected).apply(context)
                val rows = SessionStore.readSnapshot(context) { JournalCategories.list(it) }
                saved(rows,rows.firstOrNull { it.name==name.trim() }?.id.orEmpty())
            } },enabled=!busy && name.isNotBlank() && description.isNotBlank()) { Text(appText(R.string.cat_save)) }
        } })
}

@Composable
internal fun CategoryBackfill(category: JournalCategory, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var preview by remember { mutableStateOf<List<JournalBlock>?>(null) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var error by remember { mutableIntStateOf(0) }
    val rows = preview
    AlertDialog(onDismissRequest=close,title={ Text(appText(R.string.cat_backfill)+" · "+category.name) },
        text={ Column {
            if (error!=0) Text(appText(error),color=MaterialTheme.colorScheme.error)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            when {
                rows==null && busy -> JournalMeta(appText(R.string.cat_loading)+" "+progress)
                rows==null -> Text(appText(R.string.cat_backfill_info))
                rows.isEmpty() -> Text(appText(R.string.cat_none))
                else -> {
                    val all = selected.size==rows.size
                    TextButton({ selected=if (all) emptySet() else rows.mapTo(mutableSetOf()) { it.id } },enabled=!busy) {
                        Text(appText(if (all) R.string.cat_uncheck_all else R.string.cat_check_all))
                    }
                    LazyColumn(Modifier.heightIn(max=360.dp)) {
                        items(rows,key={ it.id }) { row ->
                            val checked=row.id in selected
                            Row(Modifier.fillMaxWidth().clickable(enabled=!busy) {
                                selected=if (checked) selected-row.id else selected+row.id
                            }.padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                                Checkbox(checked,null)
                                Column(Modifier.padding(start=12.dp)) {
                                    JournalMeta(formatDayTime(row.at,true))
                                    Text(row.title.displayJournalText())
                                    Text(row.body.displayJournalText(),maxLines=3,overflow=TextOverflow.Ellipsis,
                                        style=MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        } },
        dismissButton={ TextButton(close) { Text(appText(R.string.cat_cancel)) } },
        confirmButton={ TextButton({
            busy=true
            error=0
            scope.launch {
                try {
                    if (rows==null) {
                        if (!AiSettings.load(context).verified) error=R.string.cat_ai_unavailable
                        else {
                            progress=0
                            val matches=CategoryAgent.preview(context,category) { progress=it }
                            selected=matches.mapTo(mutableSetOf()) { it.id }
                            preview=matches
                        }
                    } else {
                        JournalCategories.backfill(context,category,rows.filter { it.id in selected }).apply(context)
                        close()
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { error=R.string.cat_retry }
                finally { busy=false }
            }
        },enabled=!busy && (rows==null || selected.isNotEmpty())) {
            Text(if (rows==null) appText(R.string.cat_preview) else appText(R.string.cat_add_count,category.name,selected.size))
        } })
}
