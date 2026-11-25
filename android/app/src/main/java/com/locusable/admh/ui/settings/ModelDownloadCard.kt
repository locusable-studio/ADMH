package com.locusable.admh.ui.settings

import androidx.compose.runtime.*
import com.locusable.admh.appText
import com.locusable.admh.R
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.speech.ModelState

@Composable
internal fun ModelDownloadCard(store: SpeechModelStore, standalone: Boolean = false, compact: Boolean = false) {
    val state by store.state.collectAsState()
    com.locusable.admh.ui.settings.LocalModelContent(
        if (standalone) "SenseVoice Small" else appText(R.string.speech_model), SpeechModelStore.SIZE, state == ModelState.Ready,
        progress = (state as? ModelState.Downloading)?.bytes, verifying = state == ModelState.Verifying,
        error = (state as? ModelState.Failed)?.message, compact = compact,
        updateAvailable = store.updateAvailable,
        onDownload = store::download, onCancel = store::cancel)
}

