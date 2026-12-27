package com.locusable.admh.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.theme.panel

@Composable
internal fun AppProgress(waiting: Boolean) {
    val visible by produceState(false, waiting) {
        value = false
        if (waiting) {
            kotlinx.coroutines.delay(250)
            value = true
        }
    }
    Box(Modifier.fillMaxWidth().height(4.dp)) {
        if (waiting && visible) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
internal fun AppStepIndicator(step: Int, count: Int, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().progressSemantics((step + 1f) / count),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(count) { index ->
            Spacer(Modifier.weight(1f).height(4.dp)
                .background(if (index <= step) colors.primary else colors.outlineVariant, CircleShape))
        }
    }
}

@Composable
internal fun AppIconTile(icon: Int) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(34.dp).background(colors.primaryContainer.copy(alpha = .52f), MaterialTheme.shapes.small),
        contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), null, Modifier.size(19.dp), tint = colors.primary)
    }
}

@Composable
internal fun AppPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val palette = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), shape = AppShapes.container,
        color = palette.panel, contentColor = palette.onSurface,
        border = BorderStroke(1.dp, palette.outlineVariant.copy(alpha = .54f))) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), content = content)
    }
}

@Composable
internal fun AppPill(
    text: String, enabled: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow, onClick: () -> Unit,
) {
    TextButton(onClick = onClick, enabled = enabled, shape = AppShapes.control,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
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
        Button(onClick = save, enabled = enabled && !busy, elevation = null,
            colors = if (deleteLabel == null) ButtonDefaults.buttonColors() else ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)) {
            Text(if (busy) appText(R.string.saving) else deleteLabel ?: appText(R.string.save))
        }
    }
}

@Composable
internal fun Caption(text: String) {
    Text(text, Modifier.padding(start = 4.dp, top = 18.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
