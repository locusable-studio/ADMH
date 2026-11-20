package com.locusable.admh.ui.assistant

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText

private val paragraphBreak = Regex("\\r?\\n(?:[\\t ]*\\r?\\n)+")

@Composable
internal fun ReasoningSummaryRow(summary: String, running: Boolean) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val preview = if (running && !expanded) remember(summary) {
        summary.trimEnd().split(paragraphBreak).last().lineSequence().first()
            .replace("**", "").trim()
    } else ""
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier.fillMaxWidth()
            .clickable(
                role = Role.Button,
                onClickLabel = appText(if (expanded) R.string.chat_hide_reasoning_summary else R.string.chat_expand_reasoning_summary),
            ) { expanded = !expanded }
            .heightIn(min = 48.dp).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(appText(R.string.chat_reasoning_summary), color = color, style = MaterialTheme.typography.labelMedium)
        if (preview.isNotBlank()) {
            Text(preview, Modifier.weight(1f), color = color, style = MaterialTheme.typography.bodySmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(painterResource(R.drawable.ic_chevron), contentDescription = null,
            modifier = Modifier.size(16.dp).rotate(if (expanded) 90f else 0f), tint = color)
    }
    if (expanded) {
        SelectionContainer(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            Text(summary, color = color, style = MaterialTheme.typography.bodySmall)
        }
    }
}
