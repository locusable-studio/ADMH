package com.locusable.admh.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText

@Composable
internal fun AppPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val palette = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), shape = AppShapes.container,
        color = palette.surfaceContainerLow, contentColor = palette.onSurface) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), content = content)
    }
}

@Composable
internal fun AppPill(
    text: String, enabled: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow, onClick: () -> Unit,
) {
    TextButton(onClick = onClick, enabled = enabled, shape = AppShapes.container,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        colors = ButtonDefaults.textButtonColors(containerColor = containerColor,
            contentColor = MaterialTheme.colorScheme.onSurface)) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
internal fun EditorActions(enabled: Boolean, busy: Boolean, cancel: () -> Unit, save: () -> Unit,
    skip: (() -> Unit)? = null, deleteLabel: String? = null) {
    FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        TextButton(onClick = cancel, enabled = !busy) {
            Text(appText(if (skip == null) R.string.cancel else R.string.j_cancel_remaining))
        }
        if (skip != null) TextButton(onClick = skip, enabled = !busy) { Text(appText(R.string.j_skip_task)) }
        Button(onClick = save, enabled = enabled && !busy,
            colors = if (deleteLabel == null) ButtonDefaults.buttonColors() else ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)) {
            Text(if (busy) appText(R.string.saving) else deleteLabel ?: appText(R.string.save))
        }
    }
}

@Composable
internal fun Caption(text: String) {
    Text(text, Modifier.padding(top = 16.dp, bottom = 6.dp).semantics { heading() }, style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
}
