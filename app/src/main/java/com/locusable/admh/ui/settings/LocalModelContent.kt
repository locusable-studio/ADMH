package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.components.*

@Composable
internal fun LocalModelContent(
    name: String, size: Long, ready: Boolean, progress: Long? = null, verifying: Boolean = false,
    error: String? = null, description: String? = null, compact: Boolean = false,
    onDownload: () -> Unit, onCancel: (() -> Unit)? = null,
) {
    val megabytes = kotlin.math.round(size / 1_000_000.0).toLong()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!compact) {
            Text(name, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            AppDescription(if (ready) appText(R.string.local_model_downloaded, megabytes) else "$megabytes MB")
            if (!description.isNullOrBlank()) AppDescription(description)
        }
        when {
            ready -> Unit
            verifying -> LinearProgressIndicator(Modifier.fillMaxWidth())
            progress != null -> {
                LinearProgressIndicator(progress = { (progress.toFloat() / size).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(appText(R.string.download_progress, progress / 1_000_000, megabytes), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    if (onCancel != null) TextButton(onClick = onCancel) { Text(appText(R.string.cancel)) }
                }
            }
            else -> {
                if (!error.isNullOrBlank()) Text(com.locusable.admh.localizedMessage(error), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                AppPrimaryButton(appText(if (error != null) R.string.redownload else R.string.download_model), onClick = onDownload)
            }
        }
    }
}

@Composable
internal fun LocalModelSurface(content: @Composable () -> Unit) {
    Surface(shape = AppShapes.container, color = settingsContainerColor()) {
        Box(Modifier.fillMaxWidth().padding(16.dp)) { content() }
    }
}
