package com.locusable.admh.ui.memory

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locusable.admh.ui.components.LocalSearchQuery
import com.locusable.admh.ui.components.rowClick
import com.locusable.admh.ui.components.searchHighlight

private val markdownPrefix = Regex("""(?m)^\s{0,3}(?:#{1,6}\s+|>\s*|[-*+]\s+|\d+[.)]\s+|\x60{3}\w*)""")
private val markdownLink = Regex("""!?\[([^]]+)]\([^)]+\)""")
private val markdownEmphasis = Regex("""(\*\*|__|~~|\x60|\*)(.+?)\1""")
private val whitespace = Regex("""\s+""")

internal fun previewText(source: String, query: String, markdown: Boolean = false): String {
    val plain = if (markdown) source.replace(markdownPrefix, "")
        .replace(markdownLink, "$1").replace(markdownEmphasis, "$2") else source
    val text = plain.replace(whitespace, " ").trim()
    val match = text.indexOf(query.trim(), ignoreCase = true)
    if (match <= 12) return text
    val start = match - 12
    return "…" + text.substring(if (text[start].isLowSurrogate()) start - 1 else start)
}

@Composable
internal fun JournalProgress(waiting: Boolean) {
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
internal fun JournalMeta(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun ContentRow(
    title: String,
    time: String? = null,
    summary: String = "",
    footer: String? = null,
    onClick: () -> Unit,
) {
    val query = LocalSearchQuery.current
    Column(Modifier.fillMaxWidth().rowClick(onClick = onClick).heightIn(min = 48.dp).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        if (time != null) JournalMeta(time)
        Text(searchHighlight(title), style = MaterialTheme.typography.titleMedium,
            maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (summary.isNotBlank()) {
            val preview = remember(summary, query) { previewText(summary, query) }
            Text(searchHighlight(preview), style = MaterialTheme.typography.bodyMedium,
                fontSize = 14.sp, lineHeight = 22.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (footer != null) JournalMeta(footer)
    }
}
