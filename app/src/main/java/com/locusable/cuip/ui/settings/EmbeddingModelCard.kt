package com.locusable.cuip.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.locusable.cuip.R
import com.locusable.cuip.appText
import com.locusable.cuip.symbols.EmbeddingModelState
import com.locusable.cuip.symbols.EmbeddingModelStore

@Composable
internal fun EmbeddingModelCard() {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { EmbeddingModelStore.get(context) }
    val state by store.state.collectAsState()
    var confirmRemoval by remember { mutableStateOf(false) }
    if (confirmRemoval) AlertDialog(onDismissRequest = { confirmRemoval = false },
        title = { Text(appText(R.string.remove_embedding)) },
        text = { Text(appText(R.string.remove_embedding_description)) },
        confirmButton = { TextButton(onClick = { confirmRemoval = false; store.remove() }) { Text(appText(R.string.remove)) } },
        dismissButton = { TextButton(onClick = { confirmRemoval = false }) { Text(appText(R.string.cancel)) } })
    Card(Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = com.locusable.cuip.ui.settings.settingsContainerColor())) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("MiniLM", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Text(if (state == EmbeddingModelState.Ready) appText(R.string.embedding_ready) else "123 MB",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (state == EmbeddingModelState.Ready) TextButton(onClick = { confirmRemoval = true }) { Text(appText(R.string.remove)) }
}
when (val value = state) {
    EmbeddingModelState.Ready -> Unit
                is EmbeddingModelState.Downloading -> {
                    LinearProgressIndicator(progress = { value.bytes.toFloat() / EmbeddingModelStore.SIZE }, modifier = Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(appText(R.string.download_progress, value.bytes / 1_000_000, 123), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = store::cancel) { Text(appText(R.string.cancel)) }
                    }
                }
                else -> {
                    if (value is EmbeddingModelState.Failed) Text(com.locusable.cuip.localizedMessage(value.message), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                    Button(onClick = store::download, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(if (value is EmbeddingModelState.Failed) appText(R.string.redownload) else appText(R.string.download_model)) }
                }
            }
        }
    }
}
