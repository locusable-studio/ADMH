package com.locusable.admh.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun AppDescription(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun AppEmptyState(title: String, description: String? = null, onClear: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface)
        if (description != null) AppDescription(description)
        if (onClear != null) androidx.compose.material3.TextButton(onClick = onClear) {
            Text(com.locusable.admh.appText(com.locusable.admh.R.string.clear_search))
        }
    }
}

@Composable
internal fun AppSupportingText(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun AppRetryButton(onRetry: () -> Unit) {
    androidx.compose.material3.TextButton(onClick = onRetry) {
        Text(com.locusable.admh.appText(com.locusable.admh.R.string.retry_action))
    }
}
