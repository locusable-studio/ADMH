package com.locusable.admh.ui.memory

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.application.memory.CategoryAgent
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.components.AppDialog
import com.locusable.admh.ui.components.AppTextField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
internal fun CategoryEditor(old: JournalCategory?, close: () -> Unit,
    suggest: suspend (Context, String) -> Pair<String, String>? = CategoryAgent::suggest,
    saved: (List<JournalCategory>,String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var baseline by rememberSaveable(old?.id) {
        mutableStateOf(old?.let { listOf(it.name,it.description,it.icon) })
    }
    val original = old?.let { row ->
        val fields = requireNotNull(baseline)
        row.copy(name=fields[0],description=fields[1],icon=fields[2])
    }
    var typedName by rememberSaveable { mutableStateOf(original?.name) }
    var description by rememberSaveable { mutableStateOf(original?.description.orEmpty()) }
    var pickedIcon by rememberSaveable { mutableStateOf(original?.icon) }
    var busy by remember { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableIntStateOf(0) }
    val suggestion = if (original == null && description.isNotBlank() && (typedName == null || pickedIcon == null)) {
        val query = description.trim()
        var result by rememberSaveable(query) { mutableStateOf<Pair<String, String>?>(null) }
        LaunchedEffect(query) {
            if (result != null) return@LaunchedEffect
            delay(700)
            if (busy || description.trim() != query) return@LaunchedEffect
            val response = try {
                suggest(context, query)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@LaunchedEffect
            }
            ensureActive()
            if (!busy && description.trim() == query) result = response
        }
        result
    } else null
    val name = typedName ?: suggestion?.first.orEmpty()
    val selected = pickedIcon ?: suggestion?.second ?: "tag"
    suspend fun currentCatalog(): List<JournalCategory>? {
        val latest = SessionStore.readSnapshot(context) { JournalCategories.list(it) }
        if (original == null || original in latest) return latest
        val current = latest.find { it.id == original.id }
        if (current == null) {
            close()
            return null
        }
        if (typedName == original.name) typedName = current.name
        if (description == original.description) description = current.description
        if (pickedIcon == original.icon) pickedIcon = current.icon
        baseline = listOf(current.name,current.description,current.icon)
        deleting = false
        error = R.string.cat_changed
        return null
    }
    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = 0
        scope.launch {
            try { action() } catch (e: CancellationException) { throw e }
            catch (_: IllegalArgumentException) { error = R.string.cat_required }
            catch (_: Exception) { error = R.string.cat_retry }
            finally { busy = false }
        }
    }
    if (deleting && original != null) {
        fun cancelDelete() { deleting = false; error = 0 }
        AppDialog(appText(R.string.cat_delete_named, original.name), ::cancelDelete, dismissible = !busy,
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(appText(R.string.cat_keep_entries))
                    if (error != 0) Text(appText(error), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(::cancelDelete, enabled = !busy) { Text(appText(R.string.cat_cancel)) } },
            confirmButton = {
                TextButton({
                    run {
                        val expected = currentCatalog() ?: return@run
                        JournalCategories.delete(context, expected, original).apply(context)
                        close()
                    }
                }, enabled = !busy) { Text(appText(R.string.cat_delete), color = MaterialTheme.colorScheme.error) }
            })
        return
    }
    val title = appText(if (original == null) R.string.cat_create else R.string.cat_edit)
    AppDialog(title, close, dismissible = !busy, text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            JournalMeta(appText(R.string.cat_description))
            AppTextField(description, { description = it.take(500) }, Modifier.fillMaxWidth(), enabled = !busy,
                minLines = 2, maxLines = 5, placeholder = { Text(appText(R.string.cat_hint)) })
            JournalMeta(appText(R.string.cat_name))
            AppTextField(name, { typedName = it.take(40) }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true)
            JournalMeta(appText(R.string.cat_icon) + " · " + appText(CategoryIcons.byKey(selected).label))
            FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = 6, horizontalArrangement = Arrangement.SpaceEvenly) {
                for (symbol in CategoryIcons.all) {
                    IconToggleButton(checked = selected == symbol.key, onCheckedChange = { pickedIcon = symbol.key },
                        enabled = !busy, colors = IconButtonDefaults.iconToggleButtonColors(
                            checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer)) {
                        AppIcon(symbol.drawable, appText(symbol.label))
                    }
                }
            }
            if (original != null) TextButton({ error = 0; deleting = true }, enabled = !busy) {
                Text(appText(R.string.cat_delete), color = MaterialTheme.colorScheme.error)
            }
            if (error != 0) {
                val target = remember { BringIntoViewRequester() }
                Text(appText(error), Modifier.bringIntoViewRequester(target), color = MaterialTheme.colorScheme.error)
                if (error == R.string.cat_changed && original != null) {
                    JournalMeta(listOf(original.name, appText(CategoryIcons.byKey(original.icon).label),
                        original.description).joinToString(" · "))
                }
                LaunchedEffect(error) { target.bringIntoView() }
            }
        }
    }, dismissButton = {
        TextButton(close, enabled = !busy) { Text(appText(R.string.cat_cancel)) }
    }, confirmButton = {
        val focus = LocalFocusManager.current
        Button({
            focus.clearFocus()
            run {
                val expected = currentCatalog() ?: return@run
                JournalCategories.save(context, expected, original, name, description, selected).apply(context)
                val rows = SessionStore.readSnapshot(context) { JournalCategories.list(it) }
                saved(rows, rows.firstOrNull { it.name == name.trim() }?.id.orEmpty())
            }
        }, enabled = !busy && name.isNotBlank() && description.isNotBlank()) { Text(appText(R.string.cat_save)) }
    })
}
