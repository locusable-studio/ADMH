package com.locusable.admh.capture

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.components.AppShapes
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun memoryTime(at: Long, pattern: String = "MM-dd HH:mm:ss"): String =
    Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern(pattern))

@Composable
internal fun MemoryTranscriptContent(memory: MemorySegment, showTime: Boolean = true, parts: List<MemorySegment> = listOf(memory)) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val speakerLabel = when(memory.speaker.status) {
            "matched" -> memory.speakerName.orEmpty()
            "other" -> appText(R.string.speaker_other)
            "unidentified" -> appText(R.string.speaker_unknown)
            else -> ""
        }
        if (showTime || speakerLabel.isNotBlank()) Text(
            listOfNotNull(if (showTime) memoryTime(memory.startedAt) else null, speakerLabel.takeIf { it.isNotBlank() }).joinToString(" · "),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            parts.forEachIndexed { index, part ->
                Surface(modifier = Modifier.fillMaxWidth(), shape = AppShapes.groupedItem(index, parts.size),
                    color = MaterialTheme.colorScheme.surfaceContainer) {
                    SelectionContainer {
                        Text(part.text, Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                            style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

@Composable
internal fun MemoryTopicCard(topic: MemoryTopic, hideShort: Boolean, day: MemoryDay? = null) {
    val context=LocalContext.current
    var expanded by rememberSaveable(topic.id,day) { mutableStateOf(false) }
    var limit by remember(topic.id,day) { mutableIntStateOf(50) }
    var rows by remember(topic.id,day) { mutableStateOf<List<MemorySegment>>(emptyList()) }
    var failed by remember(topic.id,day) { mutableStateOf(false) }
    var loading by remember(topic.id,day) { mutableStateOf(false) }
    var more by remember(topic.id,day) { mutableStateOf(false) }
    var retry by remember(topic.id,day) { mutableIntStateOf(0) }
    val memoryRevision by MemoryStore.changes.collectAsState()
    LaunchedEffect(expanded,topic.revision,limit,retry,memoryRevision,day) {
        if(!expanded) return@LaunchedEffect
        loading=true
        try {
            val result=MemoryTopics.sources(context,topic.id,limit+1,day)
            more=result.size>limit
            rows=result.take(limit)
            failed=false
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) { failed=true }
        finally { loading=false }
    }
    Card(Modifier.fillMaxWidth(),shape=AppShapes.container,
        colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)) {
        val action = appText(if (expanded) R.string.memory_topic_collapse else if (topic.title.isBlank()) R.string.memory_topic_sources else R.string.memory_topic_expand)
        Row(Modifier.fillMaxWidth().clickable(onClickLabel = action) { expanded = !expanded }
            .padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val sameDay = memoryTime(topic.startedAt, "yyyy-MM-dd") == memoryTime(topic.endedAt, "yyyy-MM-dd")
                Text(memoryTime(topic.startedAt, "MM-dd HH:mm") + "–" +
                    memoryTime(topic.endedAt, if (sameDay) "HH:mm" else "MM-dd HH:mm"),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (topic.title.isNotBlank()) Text(topic.title, style = MaterialTheme.typography.titleMedium)
            }
            Box(Modifier.rotate(if (expanded) 90f else 0f)) {
                com.locusable.admh.ui.common.AppIcon(R.drawable.ic_chevron)
            }
        }
        if (expanded) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (topic.summary.isNotBlank()) SelectionContainer { Text(topic.summary, style = MaterialTheme.typography.bodyMedium) }
                if (failed) com.locusable.admh.ui.components.AppErrorState(appText(R.string.read_failed)) { retry++ }
                val visible = if (hideShort) rows.filterNot { isSingleCharacterMemory(it.text) } else rows
                memoryTranscriptGroups(visible).forEach { parts ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    MemoryTranscriptContent(parts.first(), parts = parts)
                }
                if (!loading && !failed && rows.isNotEmpty() && visible.isEmpty()) {
                    Text(appText(R.string.memory_short_filter_empty), style = MaterialTheme.typography.bodyMedium)
                }
                if (more) OutlinedButton(onClick = { limit += 50 }, enabled = !loading, modifier = Modifier.fillMaxWidth()) {
                    Text(appText(R.string.memory_load_more))
                }
            }
        }

    }
}

@Composable
internal fun PendingMemoryCard(memory: MemorySegment, parts: List<MemorySegment> = listOf(memory)) {
    var expanded by rememberSaveable(memory.id) { mutableStateOf(false) }
    val action = appText(if (expanded) R.string.memory_topic_collapse else R.string.memory_topic_sources)
    Card(Modifier.fillMaxWidth(), shape = AppShapes.container,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().clickable(onClickLabel = action) { expanded = !expanded }.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(memoryTime(memory.startedAt) + "–" + memoryTime(memory.endedAt,
                if (memoryTime(memory.startedAt,"yyyy-MM-dd") == memoryTime(memory.endedAt,"yyyy-MM-dd")) "HH:mm:ss" else "MM-dd HH:mm:ss"),
                modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Box(Modifier.rotate(if (expanded) 90f else 0f)) {
                com.locusable.admh.ui.common.AppIcon(R.drawable.ic_chevron)
            }
        }
        if (expanded) Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
            MemoryTranscriptContent(memory, showTime = false, parts = parts)
        }
    }
}
