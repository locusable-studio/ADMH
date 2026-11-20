package com.locusable.admh.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.settings.CustomVocabulary
import com.locusable.admh.data.settings.HighlightVocabulary
import com.locusable.admh.ui.components.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CustomVocabularyPage(padding: PaddingValues, highlight: Boolean = false) {
    val context = LocalContext.current
    var terms by remember(context, highlight) {
        mutableStateOf(if (highlight) HighlightVocabulary.load(context)
            else CustomVocabulary.words(CustomVocabulary.load(context)).associateWith { "" })
    }
    val words = terms.keys
    val darkTheme = highlightDarkTheme()
    var query by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var draft by rememberSaveable { mutableStateOf("") }
    var draftColor by rememberSaveable { mutableStateOf(HighlightColor.RED.name) }
    var saveFailed by remember { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun persist(next: Map<String, String>) {
        if (saving) return
        val original = terms
        saving = true
        saveFailed = false
        scope.launch {
            try {
                val (success, latest) = withContext(Dispatchers.IO) {
                    if (highlight) synchronized(HighlightVocabulary) {
                        val current = HighlightVocabulary.load(context)
                        (current == original && HighlightVocabulary.save(context, next)) to current
                    } else synchronized(CustomVocabulary) {
                        val current = CustomVocabulary.words(CustomVocabulary.load(context)).associateWith { "" }
                        (current == original && CustomVocabulary.save(context, next.keys.joinToString("\n"))) to current
                    }
                }
                if (success) { terms = next; editing = null; deleting = false }
                else {
                    if (latest != original) {
                        terms = latest
                        if (editing?.let { it.isNotEmpty() && it !in latest } == true) editing = null
                    }
                    saveFailed = true
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { saveFailed = true }
            finally { saving = false }
        }
    }
    val visible = remember(terms, query) { words.filter { it.contains(query.trim(), ignoreCase = true) } }
    AppCollectionList(rememberLazyListState(), padding, header = {
        val destination = if (highlight) SettingsDestination.HIGHLIGHT_VOCABULARY else SettingsDestination.CUSTOM_VOCABULARY
        SettingsPageTitle(appText(destination.title), actions = {
            Text("${words.size}/500", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        })
        if (words.isNotEmpty()) AppSearchField(query, { query = it }, appText(R.string.custom_vocabulary_search))
    }) {
        if (words.isNotEmpty() && visible.isEmpty()) item {
            AppEmptyState(appText(R.string.custom_vocabulary_no_results))
        }
        items(visible, key = { it }) { word ->
            SettingsGroup {
                SettingsRow(word, titleColor = HighlightColor.entries.firstOrNull { it.name == terms[word] }
                    ?.color(darkTheme) ?: Color.Unspecified) {
                    if (!saving) {
                        editing = word
                        draft = word
                        draftColor = terms.getValue(word).ifEmpty { HighlightColor.RED.name }
                        deleting = false
                        saveFailed = false
                    }
                }
            }
        }
        item {
            AppPrimaryButton(appText(R.string.custom_vocabulary_add), enabled = words.size < 500 && !saving) {
                editing = ""; draft = ""; deleting = false
                draftColor = HighlightColor.RED.name; saveFailed = false
            }
        }
    }
    editing?.let { original ->
        val term = draft.trim()
        val duplicate = words.any { it != original && it.equals(term, ignoreCase = highlight) }
        val value = if (highlight) draftColor else ""
        val next = if (original.isEmpty()) terms + (term to value) else terms.entries.associate {
            if (it.key == original) term to value else it.key to it.value
        }
        val error = when {
            term.isEmpty() -> null
            duplicate -> R.string.custom_vocabulary_duplicate
            term.any(Char::isISOControl) || !CustomVocabulary.valid(term) -> R.string.custom_vocabulary_invalid
            !CustomVocabulary.valid(next.keys.joinToString("\n")) -> R.string.custom_vocabulary_limit
            else -> null
        }
        val valid = term.isNotEmpty() && error == null
        val showColors = highlight && !deleting
        val changed = term != original || terms[original] != value
        fun save() { if (valid && changed && !saving) persist(next) }
        val dismiss: () -> Unit = { if (!saving) { editing = null; deleting = false } }
        val title = appText(if (deleting) R.string.custom_vocabulary_delete else if (original.isEmpty())
            R.string.custom_vocabulary_add else R.string.custom_vocabulary_edit)
        val editor: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (deleting) Text(original) else {
                    AppTextField(draft, { draft = it }, Modifier.fillMaxWidth(),
                        enabled = !saving, singleLine = true, isError = error != null,
                        placeholder = { Text(appText(R.string.custom_vocabulary_placeholder)) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { save() }))
                    error?.let {
                        Text(appText(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                if (saveFailed) Text(appText(R.string.custom_vocabulary_failed), color = MaterialTheme.colorScheme.error)
            }
        }
        val actions: @Composable () -> Unit = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                if (original.isNotEmpty() && !deleting) {
                    TextButton(enabled = !saving, onClick = { deleting = true },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                        Text(appText(R.string.custom_vocabulary_delete))
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(enabled = !saving, onClick = { if (deleting) deleting = false else editing = null }) {
                    Text(appText(R.string.cancel))
                }
                TextButton(enabled = !saving && (deleting || (valid && changed)), onClick = {
                    if (deleting) persist(terms - original) else save()
                }) {
                    Text(appText(if (saving) R.string.saving else if (deleting) R.string.custom_vocabulary_delete else R.string.save))
                }
            }
        }
        if (showColors) {
            BasicAlertDialog(
                onDismissRequest = dismiss,
                modifier = Modifier.padding(horizontal = 12.dp).widthIn(max = 408.dp).fillMaxWidth(),
                properties = DialogProperties(usePlatformDefaultWidth = false),
            ) {
                Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(title, Modifier.padding(horizontal = 24.dp).semantics { heading() },
                            style = MaterialTheme.typography.headlineSmall)
                        Box(Modifier.padding(horizontal = 24.dp)) { editor() }
                        HighlightColorRow(draftColor, !saving, darkTheme) { draftColor = it }
                        Box(Modifier.padding(horizontal = 24.dp)) { actions() }
                    }
                }
            }
        } else {
            AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = editor, confirmButton = actions)
        }
    }
}

@Composable
private fun HighlightColorRow(selectedColor: String, enabled: Boolean, darkTheme: Boolean, onSelect: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).horizontalScroll(rememberScrollState()).selectableGroup(),
        horizontalArrangement = Arrangement.Center,
    ) {
        HighlightColor.entries.forEach { option ->
            val selected = selectedColor == option.name
            val label = appText(option.label)
            val color = option.color(darkTheme)
            Box(
                Modifier.size(48.dp).selectable(selected, enabled = enabled, role = Role.RadioButton) { onSelect(option.name) }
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
