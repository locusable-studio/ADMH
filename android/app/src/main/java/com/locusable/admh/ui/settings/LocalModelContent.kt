package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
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
            AppDescription("$megabytes MB")
        }
        Box(Modifier.fillMaxWidth().heightIn(min = 52.dp), contentAlignment = Alignment.CenterStart) {
            when {
                ready -> AppSupportingText(appText(R.string.local_model_downloaded))
                verifying || progress != null -> Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (verifying) {
                            AppSupportingText(appText(R.string.checking_model))
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        } else if (progress != null) {
                            AppSupportingText(appText(R.string.download_progress, progress / 1_000_000, megabytes))
                            LinearProgressIndicator(
                                progress = { (progress.toFloat() / size).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    if (!verifying && onCancel != null) {
                        TextButton(onClick = onCancel) { Text(appText(R.string.cancel)) }
                    }
                }
                else -> AppPrimaryButton(appText(when {
                    updateAvailable -> R.string.update_local_model
                    error != null -> R.string.redownload
                    else -> R.string.download_model
                }), onClick = onDownload)
            }
        }
        if (error != null && !ready && !verifying && progress == null) {
            Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
internal fun LocalModelSurface(content: @Composable () -> Unit) {
    Surface(shape = AppShapes.container, color = settingsContainerColor()) {
        Box(Modifier.fillMaxWidth().padding(16.dp)) { content() }
    }
}
