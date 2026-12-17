package com.locusable.admh.ui.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.memory.DailySummary
import com.locusable.admh.ui.components.AppShapes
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
internal fun JournalSummaryRow(summary: DailySummary, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val title = remember(summary.title) { previewText(summary.title, "", markdown = true) }
    val excerpt = remember(summary) { previewText(summary.abstract.ifBlank { summary.body }, "", markdown = true) }
    Column(
        Modifier.fillMaxWidth()
            .background(colors.primaryContainer.copy(alpha = .55f), AppShapes.container)
            .rowClick(shape = AppShapes.container, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 13.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(painterResource(R.drawable.ic_ai), null, Modifier.size(16.dp), tint = colors.primary)
            Text(appText(R.string.memory_daily_summary), Modifier.weight(1f), color = colors.primary,
                style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
            Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp), tint = colors.primary)
        }
        if (title.isNotBlank()) {
            Text(searchHighlight(title), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium, color = colors.onSurface,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (excerpt.isNotBlank() && excerpt != title) {
            Text(searchHighlight(excerpt), style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun ContentRow(
    title: String,
    time: String,
    summary: String,
    subtopic: Boolean,
    onClick: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().rowClick(onClick = onClick).heightIn(min = 48.dp).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        JournalMeta(if (subtopic) time + "  ·  " + appText(R.string.j_subtopic) else time)
        Text(searchHighlight(title),
            style = if (subtopic) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
            maxLines = 3, overflow = TextOverflow.Ellipsis)
        EntryExcerpt(summary)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PageRow(name: String, count: Int, description: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().rowClick(onClick = onClick).heightIn(min = 48.dp).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            Text(searchHighlight(name), Modifier.padding(end = 12.dp), style = MaterialTheme.typography.titleMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            JournalMeta(appText(R.string.j_count, count))
        }
        EntryExcerpt(description)
    }
}

@Composable
private fun EntryExcerpt(summary: String) {
    if (summary.isBlank()) return
    val query = LocalSearchQuery.current
    val preview = remember(summary, query) { previewText(summary, query) }
    Text(searchHighlight(preview), style = MaterialTheme.typography.bodyMedium,
        fontSize = 14.sp, lineHeight = 22.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun MessageResult(preview: String, user: Boolean, time: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().rowClick(onClick = onClick).padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        JournalMeta(appText(if (user) R.string.speaker_me else R.string.j_assistant) + "  ·  " + time)
        Text(searchHighlight(preview), style = MaterialTheme.typography.bodyMedium,
            maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}
