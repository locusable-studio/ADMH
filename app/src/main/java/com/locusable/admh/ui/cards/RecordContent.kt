package com.locusable.admh.ui.cards

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.ui.components.CollectionCardMetadata
import com.locusable.admh.ui.components.searchHighlight

@Composable
internal fun RecordContent(record: CardRecord, hasSelfParticipation: Boolean) {
    val label = when (record.category) { "todo" -> appText(R.string.todo); "item" -> appText(R.string.item); "ledger" -> appText(R.string.ledger); "measurement" -> appText(R.string.measurement); "note" -> appText(R.string.note); else -> appText(R.string.records) }
    val icon = when (record.category) { "todo" -> if (record.archived) R.drawable.ic_archive else R.drawable.ic_reminder; "item" -> R.drawable.ic_inventory; "ledger" -> R.drawable.ic_ledger; "measurement" -> R.drawable.ic_measurement; else -> R.drawable.ic_note }
    val heading = cardHeading(record)
    val typography = MaterialTheme.typography
    val foreground = recordForegroundColor()
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CollectionCardMetadata(label, record.timeLabel, secondary, hasSelfParticipation) {
            if (record.aiState == "pending" && !record.archived) ClassificationIndicator(size = 16.dp, color = secondary)
            else Icon(painterResource(icon), null, Modifier.size(16.dp), tint = secondary)
        }
        if (heading.isNotBlank()) Text(searchHighlight(heading), style = typography.titleMedium,
            fontWeight = FontWeight.Medium, color = foreground)
        when (record.category) {
            "ledger" -> LedgerCardContent(record)
            "measurement" -> record.measurementEntry?.let { entry ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(searchHighlight(entry.metric), style = typography.labelMedium, color = secondary)
                    RecordCardValue(entry.quantity)
                }
            }
            "todo" -> Text(searchHighlight(record.todoTitle.ifBlank { appText(R.string.task) }),
                style = typography.titleMedium, fontWeight = FontWeight.Medium, color = foreground)
            "item" -> {
                val visibleItems = record.items.filter { record.archived || !it.archived }
                visibleItems.forEach { item ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        RecordCardField(item.name, typography.titleMedium, foreground, FontWeight.Medium) {
                            ItemSymbol(item.symbol, tint = foreground)
                        }
                        RecordCardField(item.location.ifBlank { appText(R.string.missing_location) }, typography.bodyMedium,
                            if (item.location.isBlank()) secondary else foreground) {
                            Icon(painterResource(R.drawable.ic_location), null, Modifier.size(16.dp), tint = secondary)
                        }
                    }
                }
                if (record.items.isEmpty()) Text(
                    if (record.aiState == "pending") appText(R.string.extracting_item) else appText(R.string.no_location),
                    style = typography.bodyMedium, color = secondary)
            }
            else -> if (record.archived) {
                Text(searchHighlight(record.displayText), style = typography.bodyMedium, color = foreground)
            } else SelectionContainer(Modifier.fillMaxWidth()) {
                Text(searchHighlight(record.displayText), style = typography.bodyMedium, color = foreground)
            }
        }
        if (record.memorySources.isNotEmpty() && (record.category == "item" || record.category == "measurement")) {
            val supporting = cardSupportingText(record)
            if (supporting.isNotBlank()) Text(searchHighlight(supporting), style = typography.bodyMedium, color = secondary)
        }
        val tags = record.tags.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (tags.isNotEmpty()) Text(searchHighlight(tags.joinToString("  ") { "#$it" }),
            style = typography.labelSmall, color = secondary)
    }
}

@Composable
internal fun RecordCardValue(value: String) {
    Text(searchHighlight(value), style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
        fontWeight = FontWeight.Medium, color = recordForegroundColor())
}

@Composable
internal fun RecordCardField(value: String, style: TextStyle, color: Color, weight: FontWeight? = null,
    icon: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.width(24.dp).heightIn(min = 20.dp), contentAlignment = Alignment.Center) { icon() }
        Text(searchHighlight(value), modifier = Modifier.weight(1f), style = style, fontWeight = weight, color = color)
    }
}
