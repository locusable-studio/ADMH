package com.locusable.admh.ui.settings

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.speaker.*

@Composable
internal fun SpeakerModelCard() {
    val context = LocalContext.current
    val store = remember(context) { SpeakerModelStore.get(context) }
    val state by store.state.collectAsState()
    LocalModelSurface {
        LocalModelContent("CAMPPlus · Pyannote", SpeakerModelStore.SIZE, state == SpeakerModelState.Ready,
            progress = (state as? SpeakerModelState.Downloading)?.bytes,
            error = (state as? SpeakerModelState.Failed)?.message, description = appText(R.string.speaker_model_hint),
            onDownload = store::download, onCancel = store::cancel)
    }
}
