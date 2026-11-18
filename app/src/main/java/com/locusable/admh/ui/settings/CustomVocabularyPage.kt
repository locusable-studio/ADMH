package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.settings.CustomVocabulary
import com.locusable.admh.ui.components.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun CustomVocabularyPage(padding: PaddingValues) {
    val context = LocalContext.current
    var words by remember { mutableStateOf(CustomVocabulary.words(CustomVocabulary.load(context))) }
    var query by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var draft by rememberSaveable { mutableStateOf("") }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun persist(next: List<String>) {
        if (saving) return
        saving = true
        failed = false
        scope.launch {
            try {
                val success = withContext(Dispatchers.IO) { CustomVocabulary.save(context, next.joinToString("\n")) }
                if (success) { words = next; editing = null; deleting = false }
                else failed = true
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { failed = true }
            finally { saving = false }
        }
    }
    val visible = remember(words, query) { words.filter { it.contains(query.trim(), ignoreCase = true) } }
    AppCollectionList(rememberLazyListState(), padding, header = {
        SettingsPageTitle(appText(R.string.custom_vocabulary), actions = {
            Text("${words.size}/500", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        })
        AppSupportingText(appText(R.string.custom_vocabulary_hint))
        AppPrimaryButton(appText(R.string.custom_vocabulary_add), enabled = words.size < 500 && !saving) {
            editing = ""; draft = ""; failed = false; deleting = false
        }
        if (words.isNotEmpty()) AppSearchField(query, { query = it }, appText(R.string.custom_vocabulary_search))
    }) {
        if (visible.isEmpty()) item {
            AppEmptyState(appText(if (words.isEmpty()) R.string.custom_vocabulary_empty else R.string.custom_vocabulary_no_results))
        }
        items(visible, key = { it }) { word ->
            SettingsGroup {
                SettingsRow(word, onClick = {
                    if (!saving) { editing = word; draft = word; failed = false; deleting = false }
                })
            }
        }
    }
    editing?.let { original ->
        val term = draft.trim()
        val duplicate = term != original && term in words
        val next = if (original.isEmpty()) words + term else words.map { if (it == original) term else it }
        val valid = term.isNotEmpty() && '\n' !in term && '\r' !in term &&
            !duplicate && CustomVocabulary.valid(next.joinToString("\n"))
        fun save() { if (valid && term != original && !saving) persist(next) }
        AlertDialog(
            onDismissRequest = { if (!saving) { editing = null; deleting = false } },
            title = { Text(appText(if (deleting) R.string.custom_vocabulary_delete else if (original.isEmpty())
                R.string.custom_vocabulary_add else R.string.custom_vocabulary_edit)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (deleting) Text(original) else {
                        AppTextField(draft, { draft = it; failed = false }, Modifier.fillMaxWidth(),
                            enabled = !saving, singleLine = true,
                            placeholder = { Text(appText(R.string.custom_vocabulary_placeholder)) },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { save() }))
                        if (duplicate) Text(appText(R.string.custom_vocabulary_duplicate), color = MaterialTheme.colorScheme.error)
                        else if (draft.isNotEmpty() && !valid) Text(appText(R.string.custom_vocabulary_invalid), color = MaterialTheme.colorScheme.error)
                        if (original.isNotEmpty()) TextButton(enabled = !saving, onClick = { deleting = true; failed = false }) {
                            Text(appText(R.string.custom_vocabulary_delete), color = MaterialTheme.colorScheme.error)
                        }
                    }
                    if (failed) Text(appText(R.string.custom_vocabulary_failed), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(enabled = !saving && (deleting || (valid && term != original)), onClick = {
                    if (deleting) persist(words.filterNot { it == original }) else save()
                }) { Text(appText(if (saving) R.string.saving else if (deleting) R.string.custom_vocabulary_delete else R.string.save)) }
            },
            dismissButton = {
                TextButton(enabled = !saving, onClick = { if (deleting) deleting = false else editing = null }) {
                    Text(appText(R.string.cancel))
                }
            })
    }
}
