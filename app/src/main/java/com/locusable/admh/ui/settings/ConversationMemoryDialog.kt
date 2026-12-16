package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.session.ConversationMemory
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.locusable.admh.ui.components.EditorActions
import com.locusable.admh.ui.components.AppTextField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ConversationMemoryDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf<ConversationMemory.Snapshot?>(null) }
    var draft by rememberSaveable { mutableStateOf<String?>(null) }
    var draftRevision by rememberSaveable { mutableStateOf<Long?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    var conflict by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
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
    Dialog(onDismissRequest={ if(!saving) onDismiss() },properties=DialogProperties(usePlatformDefaultWidth=false)) {
        SettingsScaffold(onBack={ if(!saving) onDismiss() }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                SettingsPageTitle(title)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                com.locusable.admh.ui.components.Caption(appText(R.string.long_term_memory_description))
                AppTextField(
                    value = text,
                    onValueChange = {
                        if (draft == null) draftRevision = saved?.revision
                        draft = it
                        saveFailed = false
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 168.dp, max = 224.dp)
                        .semantics { contentDescription = title },
                    enabled = saved != null && !saving,
                    isError = !fits,
                )
                Text(
                    appText(R.string.long_term_memory_limit, text.codePointCount(0, text.length), ConversationMemory.MAX_LENGTH),
                    modifier = Modifier.align(Alignment.End),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (fits) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
                val message = when {
                    loadFailed -> appText(R.string.read_failed)
                    saveFailed -> appText(R.string.save_failed)
                    conflict -> appText(R.string.long_term_memory_conflict)
                    else -> null
                }
                if (message != null) Text(message, color = MaterialTheme.colorScheme.error)
                }
                EditorActions(enabled = saved != null && text != saved?.text && fits, busy = saving, cancel = onDismiss) {
                    saving = true
                    saveFailed = false
                    scope.launch {
                        try {
                            val revision = draftRevision ?: checkNotNull(saved).revision
                            val (written, latest) = withContext(Dispatchers.IO) {
                                ConversationMemory.replace(context, revision, text) to ConversationMemory.read(context)
                            }
                            saved = latest
                            conflict = !written
                            if (written) {
                                onDismiss()
                            } else draftRevision = latest.revision
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            saveFailed = true
                        } finally {
                            saving = false
                        }
                    }
                }
            }
        }
    }
}
