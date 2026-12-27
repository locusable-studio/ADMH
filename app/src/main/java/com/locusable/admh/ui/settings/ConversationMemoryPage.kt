package com.locusable.admh.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.ui.components.AppSupportingText
import com.locusable.admh.ui.components.AppTextField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ConversationMemoryPage(padding: PaddingValues) {
    val back = checkNotNull(LocalPageBack.current)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf<ConversationMemory.Snapshot?>(null) }
    var draft by rememberSaveable { mutableStateOf<String?>(null) }
    var draftRevision by rememberSaveable { mutableStateOf<Long?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    var conflict by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(context, retry) {
        loadFailed = false
        try {
            saved = withContext(Dispatchers.IO) { ConversationMemory.read(context) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            loadFailed = true
        }
    }
    val text = draft ?: saved?.text.orEmpty()
    val fits = ConversationMemory.fits(text)
    val title = appText(R.string.long_term_memory)
    fun save() {
        if (saving) return
        val revision = draftRevision ?: return
        saving = true
        saveFailed = false
        scope.launch(Dispatchers.Main.immediate) {
            val latest = try {
                withContext(Dispatchers.IO) {
                    if (ConversationMemory.replace(context, revision, text)) null else ConversationMemory.read(context)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                saveFailed = true
                return@launch
            } finally {
                saving = false
            }
            if (latest == null) {
                back()
            } else {
                saved = latest
                draftRevision = latest.revision
                conflict = latest.text != text
            }
        }
    }

    BackHandler(enabled = saving) {}
    SettingsPage(title, padding, onBack = { if (!saving) back() }, actions = {
        TextButton(onClick = ::save, enabled = saved != null && text != saved?.text && fits && !saving) {
            Text(appText(if (saving) R.string.saving else R.string.save))
        }
    }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AppSupportingText(appText(R.string.long_term_memory_description), Modifier.weight(1f).alignByBaseline())
            val max = ConversationMemory.MAX_LENGTH
            val counterStyle = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
            val counterWidth = rememberTextMeasurer().measure(appText(R.string.long_term_memory_limit, max, max), counterStyle).size.width
            Text(appText(R.string.long_term_memory_limit, text.codePointCount(0, text.length), max),
                Modifier.widthIn(min = with(LocalDensity.current) { counterWidth.toDp() }).alignByBaseline(),
                style = counterStyle, textAlign = TextAlign.End,
                color = if (fits) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
        }
        AppTextField(
            value = text,
            onValueChange = {
                if (draft == null) draftRevision = saved?.revision
                draft = it
                saveFailed = false
            },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = title },
            minLines = 6,
            maxLines = 8,
            enabled = saved != null && !saving,
            isError = !fits,
        )
        val message = when {
            loadFailed -> R.string.read_failed
            saveFailed -> R.string.save_failed
            conflict -> R.string.long_term_memory_conflict
            else -> null
        }
        if (message != null) Text(appText(message), color = MaterialTheme.colorScheme.error)
        if (loadFailed) com.locusable.admh.ui.components.AppRetryButton { retry++ }
        if (conflict && saved != null && text != saved?.text) {
            SettingsLabel(appText(R.string.preferences_latest))
            Text(saved?.text.orEmpty(), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = {
                draft = null
                draftRevision = null
                conflict = false
                saveFailed = false
            }, enabled = !saving) { Text(appText(R.string.preferences_use_latest)) }
        }
    }
}
