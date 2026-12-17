package com.locusable.admh.ui.settings

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.locusable.admh.symbols.*

@Composable
internal fun EmbeddingModelCard() {
    val context = LocalContext.current
    val store = remember(context) { EmbeddingModelStore.get(context) }
    val state by store.state.collectAsState()
    LocalModelSurface {
        LocalModelContent(SettingsDestination.EMBEDDING_MODEL, "MiniLM", EmbeddingModelStore.SIZE, state == EmbeddingModelState.Ready,
            progress = (state as? EmbeddingModelState.Downloading)?.bytes,
            error = (state as? EmbeddingModelState.Failed)?.message,
            onDownload = store::download, onCancel = store::cancel)
    }
}
