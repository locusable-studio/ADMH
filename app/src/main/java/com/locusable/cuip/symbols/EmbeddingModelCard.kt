package com.locusable.cuip.symbols

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun EmbeddingModelCard() {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { EmbeddingModelStore.get(context) }
    val state by store.state.collectAsState()
    var confirmRemoval by remember { mutableStateOf(false) }
    if (confirmRemoval) AlertDialog(onDismissRequest = { confirmRemoval = false },
        title = { Text("移除 Embedding 模型？") },
        text = { Text("移除后无法生成本地向量或进行向量匹配。已保存的数据不受影响。") },
        confirmButton = { TextButton(onClick = { confirmRemoval = false; store.remove() }) { Text("移除") } },
        dismissButton = { TextButton(onClick = { confirmRemoval = false }) { Text("取消") } })
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Embedding 模型", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        Text(if (state == EmbeddingModelState.Ready) "MiniLM · 已下载" else "MiniLM · 123 MB",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("用于本地向量生成与相似度匹配", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (state == EmbeddingModelState.Ready) TextButton(onClick = { confirmRemoval = true }) { Text("移除") }
}
when (val value = state) {
    EmbeddingModelState.Ready -> Unit
                is EmbeddingModelState.Downloading -> {
                    LinearProgressIndicator(progress = { value.bytes.toFloat() / EmbeddingModelStore.SIZE }, modifier = Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("已下载 ${value.bytes / 1_000_000} / 123 MB", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = store::cancel) { Text("取消") }
                    }
                }
                else -> {
                    if (value is EmbeddingModelState.Failed) Text(value.message, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                    FilledTonalButton(onClick = store::download) { Text(if (value is EmbeddingModelState.Failed) "重新下载" else "下载模型") }
                }
            }
        }
    }
}
