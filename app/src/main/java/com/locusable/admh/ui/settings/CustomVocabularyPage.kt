package com.locusable.admh.ui.settings

import androidx.compose.foundation.background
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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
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
import com.locusable.admh.data.settings.CustomVocabulary
import com.locusable.admh.data.settings.HighlightVocabulary
import com.locusable.admh.ui.components.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun CustomVocabularyPage(padding: PaddingValues) {
    var highlight by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    SettingsPage(appText(R.string.vocabulary_settings), padding, scroll = null, fixedHeader = {
        AppSectionTabs(listOf(appText(R.string.custom_vocabulary), appText(R.string.highlight_vocabulary)),
            if (highlight) 1 else 0) {
            focus.clearFocus()
            highlight = it == 1
        }
    }) {
        rememberSaveableStateHolder().SaveableStateProvider(highlight) { VocabularyTerms(highlight) }
    }
}

@Composable
private fun VocabularyTerms(highlight: Boolean) {
    val context = LocalContext.current
    var terms by remember(context, highlight) {
        mutableStateOf(if (highlight) HighlightVocabulary.load(context)
            else CustomVocabulary.load(context).associateWith { "" })
    }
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
                    if (highlight) synchronized(HighlightVocabulary) {
                        val current = HighlightVocabulary.load(context)
                        (current == original && HighlightVocabulary.save(context, next)) to current
                    } else synchronized(CustomVocabulary) {
                        val current = CustomVocabulary.load(context).associateWith { "" }
                        (current == original && CustomVocabulary.save(context, next.keys)) to current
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
    val hint = if (highlight) R.string.highlight_vocabulary_hint else R.string.custom_vocabulary_hint
    fun edit(word: String) {
        focus.clearFocus()
        editing = word
        draft = word
        draftColor = terms[word].orEmpty().ifEmpty { HighlightColor.RED.name }
        persistenceError = null
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AppTextField(query, {
            query = it
            list.requestScrollToItem(0)
        }, Modifier.weight(1f), singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            placeholder = { Text(appText(R.string.custom_vocabulary_search)) })
        TextButton(enabled = !saving && words.size < CustomVocabulary.MAX_TERMS, onClick = { edit("") }) {
            Text(appText(R.string.custom_vocabulary_add))
        }
    }
    if (editing == null) persistenceError?.let { Text(appText(it), color = MaterialTheme.colorScheme.error) }
    LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AppSupportingText(appText(hint), Modifier.weight(1f).alignByBaseline())
                AppSupportingText("${words.size} / ${CustomVocabulary.MAX_TERMS}", Modifier.alignByBaseline())
            }
        }
        if (words.isNotEmpty() && visible.isEmpty()) item {
            AppEmptyState(appText(R.string.custom_vocabulary_no_results))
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
        val duplicate = words.any { it != original && it.equals(term, ignoreCase = highlight) }
        val value = if (highlight) draftColor else ""
        val next = if (original.isEmpty()) linkedMapOf(term to value) + terms else terms.entries.associate {
            if (it.key == original) term to value else it.key to it.value
        }
        val error = when {
            term.isEmpty() -> null
            duplicate -> R.string.custom_vocabulary_duplicate
            !CustomVocabulary.validTerm(term) -> R.string.custom_vocabulary_invalid
            !CustomVocabulary.fits(next.keys) -> R.string.custom_vocabulary_limit
            else -> null
        }
        val valid = term.isNotEmpty() && error == null
        val changed = term != original || terms[original] != value
        fun save() { if (valid && changed && !saving) persist(next) }
        val dismiss: () -> Unit = { if (!saving) { editing = null; persistenceError = null } }
        val title = appText(if (original.isEmpty())
            R.string.custom_vocabulary_add else R.string.custom_vocabulary_edit)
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
                    placeholder = { Text(appText(R.string.custom_vocabulary_placeholder)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }))
                error?.let {
                    Text(appText(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                if (highlight) HighlightColorPicker(draftColor, !saving, darkTheme) { draftColor = it }
                persistenceError?.let {
                    Text(appText(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        val actions: @Composable () -> Unit = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (original.isNotEmpty()) {
                    TextButton(enabled = !saving, onClick = { persist(terms - original, R.string.delete_failed) },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                        Text(appText(R.string.delete))
                    }
                }
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                    TextButton(enabled = !saving, onClick = dismiss) {
                        Text(appText(R.string.cancel))
                    }
                    TextButton(enabled = !saving && valid && changed, onClick = { save() }) {
                        Text(appText(if (saving) R.string.saving else R.string.save))
                    }
                }
            }
        }
        AppDialog(title, dismiss, text = editor, confirmButton = actions, dismissible = !saving)
    }
}

@Composable
private fun HighlightColorPicker(selectedColor: String, enabled: Boolean, darkTheme: Boolean, onSelect: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup()) {
        HighlightColor.entries.forEach { option ->
            val selected = selectedColor == option.name
            val label = appText(option.label)
            val color = option.color(darkTheme)
            Box(
                Modifier.weight(1f).height(48.dp)
                    .choiceFeedback(selected, enabled) { if (!selected) onSelect(option.name) }
                    .semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(24.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
                    if (selected) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(16.dp),
                        tint = if (color.luminance() > .179f) Color.Black else Color.White)
                }
            }
        }
    }
}
