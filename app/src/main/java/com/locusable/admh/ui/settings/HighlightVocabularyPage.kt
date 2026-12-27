package com.locusable.admh.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.settings.HighlightVocabulary
import com.locusable.admh.ui.components.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun HighlightVocabularyPage(padding: PaddingValues) {
    SettingsPage(appText(R.string.highlight_vocabulary), padding, scroll = null) {
        VocabularyTerms()
    }
}

@Composable
private fun VocabularyTerms() {
    val context = LocalContext.current
    var terms by remember(context) { mutableStateOf(HighlightVocabulary.load(context)) }
    val words = terms.keys
    val darkTheme = highlightDarkTheme()
    val focus = LocalFocusManager.current
    val list = rememberLazyListState()
    var query by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var draft by rememberSaveable { mutableStateOf("") }
    var draftColor by rememberSaveable { mutableStateOf(HighlightColor.RED.name) }
    var persistenceError by remember { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun persist(next: Map<String, String>, failureMessage: Int = R.string.save_failed) {
        if (saving) return
        val original = terms
        saving = true
        persistenceError = null
        scope.launch {
            try {
                val (success, latest) = withContext(Dispatchers.IO) {
                    synchronized(HighlightVocabulary) {
                        val current = HighlightVocabulary.load(context)
                        (current == original && HighlightVocabulary.save(context, next)) to current
                    }
                }
                if (success) {
                    terms = next
                    if (editing == "") {
                        query = ""
                        list.requestScrollToItem(0)
                    }
                    editing = null
                }
                else {
                    if (latest != original) {
                        terms = latest
                        if (editing?.let { it.isNotEmpty() && it !in latest } == true) editing = null
                    }
                    persistenceError = failureMessage
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { persistenceError = failureMessage }
            finally { saving = false }
        }
    }
    val visible = remember(terms, query) { words.filter { it.contains(query.trim(), ignoreCase = true) } }
    fun edit(word: String) {
        focus.clearFocus()
        editing = word
        draft = word
        draftColor = terms[word].orEmpty().ifEmpty { HighlightColor.RED.name }
        persistenceError = null
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AppSearchField(query, appText(R.string.highlight_vocabulary_search), Modifier.weight(1f)) {
            query = it
            list.requestScrollToItem(0)
        }
        TextButton(enabled = !saving && words.size < HighlightVocabulary.MAX_TERMS, onClick = { edit("") }) {
            Text(appText(R.string.highlight_vocabulary_add))
        }
    }
    if (editing == null) persistenceError?.let { Text(appText(it), color = MaterialTheme.colorScheme.error) }
    LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AppSupportingText(appText(R.string.highlight_vocabulary_hint), Modifier.weight(1f).alignByBaseline())
                AppSupportingText("${words.size} / ${HighlightVocabulary.MAX_TERMS}", Modifier.alignByBaseline())
            }
        }
        if (words.isNotEmpty() && visible.isEmpty()) item {
            AppEmptyState(appText(R.string.highlight_vocabulary_no_results))
        }
        itemsIndexed(visible, key = { _, word -> word }) { index, word ->
            SettingsGroup(shape = AppShapes.groupedItem(index, visible.size)) {
                SettingsRow(word, navigates = false, titleColor = HighlightColor.entries.firstOrNull { it.name == terms[word] }
                    ?.color(darkTheme) ?: Color.Unspecified, enabled = !saving) { edit(word) }
            }
        }
    }
    editing?.let { original ->
        val term = draft.trim()
        val duplicate = words.any { it != original && it.equals(term, ignoreCase = true) }
        val value = draftColor
        val next = if (original.isEmpty()) linkedMapOf(term to value) + terms else terms.entries.associate {
            if (it.key == original) term to value else it.key to it.value
        }
        val error = when {
            term.isEmpty() -> null
            duplicate -> R.string.highlight_vocabulary_duplicate
            !HighlightVocabulary.validTerm(term) -> R.string.highlight_vocabulary_invalid
            !HighlightVocabulary.fits(next.keys) -> R.string.highlight_vocabulary_limit
            else -> null
        }
        val valid = term.isNotEmpty() && error == null
        val changed = term != original || terms[original] != value
        fun save() { if (valid && changed && !saving) persist(next) }
        val dismiss: () -> Unit = { if (!saving) { editing = null; persistenceError = null } }
        val title = appText(if (original.isEmpty())
            R.string.highlight_vocabulary_add else R.string.highlight_vocabulary_edit)
        val editor: @Composable () -> Unit = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val editorFocus = remember { FocusRequester() }
                LaunchedEffect(Unit) { editorFocus.requestFocus() }
                AppTextField(draft, { draft = it.replace(Regex("[\r\n]+"), " ") },
                    Modifier.fillMaxWidth().focusRequester(editorFocus),
                    enabled = !saving, singleLine = true, isError = error != null,
                    placeholder = { Text(appText(R.string.highlight_vocabulary_placeholder)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }))
                error?.let {
                    Text(appText(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                HighlightColorPicker(draftColor, !saving, darkTheme) { draftColor = it }
                persistenceError?.let {
                    Text(appText(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        AppDialog(title, dismiss, text = editor, dismissible = !saving,
            leadingButton = {
                if (original.isNotEmpty()) {
                    TextButton(enabled = !saving, onClick = { persist(terms - original, R.string.delete_failed) },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                        Text(appText(R.string.delete))
                    }
                }
            },
            dismissButton = {
                TextButton(enabled = !saving, onClick = dismiss) { Text(appText(R.string.cancel)) }
            },
            confirmButton = {
                Button(enabled = !saving && valid && changed, onClick = { save() }, elevation = null) {
                    Text(appText(if (saving) R.string.saving else R.string.save))
                }
            })
    }
}

@Composable
private fun HighlightColorPicker(selectedColor: String, enabled: Boolean, darkTheme: Boolean, onSelect: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup()) {
        HighlightColor.entries.forEach { option ->
            val selected = selectedColor == option.name
            val label = appText(option.label)
            val color = option.color(darkTheme)
            val source = remember { MutableInteractionSource() }
            val pressed by source.collectIsPressedAsState()
            Box(
                Modifier.weight(1f).height(48.dp)
                    .choiceFeedback(selected, enabled, highlightSelection = false, source = source) {
                        if (!selected) onSelect(option.name)
                    }
                    .semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) {
                if (selected) Box(Modifier.size(34.dp).border(2.dp, color, CircleShape))
                Box(Modifier.size(24.dp).background(if (pressed) color.copy(alpha = .7f) else color, CircleShape),
                    contentAlignment = Alignment.Center) {
                    if (selected) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(16.dp),
                        tint = if (color.luminance() > .179f) Color.Black else Color.White)
                }
            }
        }
    }
}
