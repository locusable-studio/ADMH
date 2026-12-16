package com.locusable.admh.ui.settings

import androidx.compose.runtime.*
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.speech.ModelState

@Composable
internal fun ModelDownloadCard(store: SpeechModelStore) {
    val state by store.state.collectAsState()
    LocalModelContent(
        SettingsDestination.SPEECH_MODEL, "SenseVoice Small", SpeechModelStore.SIZE, state == ModelState.Ready,
        progress = (state as? ModelState.Downloading)?.bytes, verifying = state == ModelState.Verifying,
        error = (state as? ModelState.Failed)?.message,
        onDownload = store::download, onCancel = store::cancel)
}

