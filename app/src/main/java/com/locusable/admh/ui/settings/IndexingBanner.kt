package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.index.VectorIndexWorker
import com.locusable.admh.data.index.IndexingStatus
import com.locusable.admh.data.index.IndexingProgress
import com.locusable.admh.speech.*

@Composable
internal fun IndexingBanner(modifier: Modifier = Modifier, onOpenModels: () -> Unit) {
    val progress by IndexingStatus.state.collectAsState()
    val context = LocalContext.current
    IndexingBannerContent(progress, onOpenModels, { VectorIndexWorker.enqueue(context, replace = true) }, modifier)
}

@Composable
internal fun IndexingBannerContent(progress: IndexingProgress, onOpenModels: () -> Unit, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    when (progress.phase) {
        "failed" -> com.locusable.admh.ui.components.AppErrorState(appText(R.string.indexing_failed), onRetry)
        "waiting_model" -> SettingsGroup {
            SettingsRow(appText(R.string.embedding_model), appText(R.string.indexing_waiting), R.drawable.ic_ai, onClick = onOpenModels)
        }
    }
}
