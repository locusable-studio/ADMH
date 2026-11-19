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
    error: String? = null, compact: Boolean = false,
    updateAvailable: Boolean = false,
    onDownload: () -> Unit, onCancel: (() -> Unit)? = null,
) {
    val megabytes = kotlin.math.round(size / 1_000_000.0).toLong()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!compact) {
            Text(name, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            AppDescription(if (ready) appText(R.string.local_model_downloaded, megabytes) else "$megabytes MB")
        }
        when {
            ready -> Unit
            verifying -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                AppSupportingText(appText(R.string.checking_model))
            }
            progress != null -> {
                LinearProgressIndicator(progress = { (progress.toFloat() / size).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(appText(R.string.download_progress, progress / 1_000_000, megabytes), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                    if (onCancel != null) TextButton(onClick = onCancel) { Text(appText(R.string.cancel)) }
                }
            }
            else -> {
                if (error != null) Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                AppPrimaryButton(appText(when {
                    updateAvailable -> R.string.update_local_model
                    error != null -> R.string.redownload
                    else -> R.string.download_model
                }), onClick = onDownload)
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
