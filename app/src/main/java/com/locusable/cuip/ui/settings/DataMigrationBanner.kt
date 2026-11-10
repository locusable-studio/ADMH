package com.locusable.cuip.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.locusable.cuip.R
import com.locusable.cuip.appText
import com.locusable.cuip.data.index.VectorIndexWorker
import com.locusable.cuip.data.migration.DataMigration
import com.locusable.cuip.data.migration.MigrationProgress
import com.locusable.cuip.speech.*

@Composable
internal fun DataMigrationBanner(modifier: Modifier = Modifier, onOpenModels: () -> Unit) {
    val progress by DataMigration.state.collectAsState()
    val context = LocalContext.current
    MigrationBannerContent(progress, onOpenModels, { VectorIndexWorker.enqueue(context, replace = true) }, modifier)
}

@Composable
internal fun MigrationBannerContent(progress: MigrationProgress, onOpenModels: () -> Unit, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    if (progress.phase == "idle") return
    Surface(color = settingsContainerColor(), contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(24.dp), modifier = modifier.fillMaxWidth().testTag("data-migration")) {
        val waiting = progress.phase == "waiting_model"
        val failed = progress.phase == "failed"
        Column(Modifier.padding(horizontal = 16.dp, vertical = if (waiting || failed) 4.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(appText(when (progress.phase) {
                    "preparing" -> R.string.migration_preparing
                    "waiting_model" -> R.string.migration_waiting
                    "failed" -> R.string.migration_failed
                    else -> R.string.migration_running
                }), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                if (waiting || failed) TextButton(onClick = if (waiting) onOpenModels else onRetry) {
                    Text(appText(if (waiting) R.string.migration_open_models else R.string.migration_retry))
                } else if (progress.total > 0) {
                    Text(appText(R.string.migration_count, progress.completed, progress.total),
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (!waiting && !failed) {
                if (progress.total > 0) LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
