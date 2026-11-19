package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.ui.components.AppTextField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

@Composable
internal fun ConversationMemorySettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf<String?>(null) }
    var draft by rememberSaveable { mutableStateOf<String?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        ConversationMemory.observe(context).catch { loadFailed = true }.collect { saved = it }
    }
    val text = draft ?: saved.orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(appText(R.string.long_term_memory_description), style = MaterialTheme.typography.bodyMedium)
        AppTextField(
            value = text,
            onValueChange = { draft = it; saveFailed = false },
            modifier = Modifier.fillMaxWidth().height(320.dp),
            enabled = saved != null && !saving,
            label = { Text(appText(R.string.long_term_memory)) },
            isError = text.length > ConversationMemory.MAX_LENGTH,
        )
        val message = when {
            loadFailed -> appText(R.string.read_failed)
            saveFailed -> appText(R.string.long_term_memory_save_failed)
            text.length > ConversationMemory.MAX_LENGTH ->
                appText(R.string.long_term_memory_limit, ConversationMemory.MAX_LENGTH)
            else -> null
        }
        if (message != null) Text(message, color = MaterialTheme.colorScheme.error)
        Button(
            modifier = Modifier.align(Alignment.End),
            enabled = saved != null && !saving && text != saved && text.length <= ConversationMemory.MAX_LENGTH,
            onClick = {
                saving = true
                saveFailed = false
                scope.launch {
                    try {
                        ConversationMemory.save(context, text)
                        saved = text
                        draft = null
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        saveFailed = true
                    } finally {
                        saving = false
                    }
                }
            },
        ) { Text(appText(R.string.save)) }
    }
}
