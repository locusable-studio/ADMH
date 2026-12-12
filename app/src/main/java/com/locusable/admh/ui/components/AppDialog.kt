package com.locusable.admh.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics

@Composable
internal fun AppDialog(
    title: String,
    onDismissRequest: () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        shape = AppShapes.container,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        },
        text = text,
        confirmButton = confirmButton,
        dismissButton = dismissButton,
    )
}
