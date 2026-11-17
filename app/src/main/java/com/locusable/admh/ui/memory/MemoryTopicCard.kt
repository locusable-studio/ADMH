package com.locusable.admh.ui.memory

import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.isSingleCharacterMemory
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.domain.memory.MemoryTopic
import com.locusable.admh.data.memory.MemoryTopics

import com.locusable.admh.capture.*

import androidx.compose.foundation.layout.*
import com.locusable.admh.ui.components.disclosureClick
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.components.AppShapes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun memoryTime(at: Long, pattern: String = "MM-dd HH:mm:ss"): String =
    Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern(pattern))

@Composable
internal fun MemoryTranscriptContent(memory: MemorySegment, showTime: Boolean = true, parts: List<MemorySegment> = listOf(memory),
    speakerRecognition: Boolean = com.locusable.admh.ui.settings.rememberSpeakerRecognitionEnabled(),
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val speakerLabel = if (!speakerRecognition) "" else when(memory.speaker.status) {
            "matched" -> memory.speakerName?.takeIf { it.isNotBlank() } ?: appText(R.string.speaker_other)
            "other", "unidentified" -> appText(R.string.speaker_other)
            else -> ""
        }
        if (showTime || speakerLabel.isNotBlank()) Text(
            buildAnnotatedString {
                if (showTime) append(memoryTime(memory.startedAt))
                if (speakerLabel.isNotBlank()) {
                    if (showTime) append(" · ")
                    if (memory.speaker.status == "matched" && !memory.speakerName.isNullOrBlank()) {
                        withStyle(SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)) {
                            append(speakerLabel)
                        }
                    } else append(speakerLabel)
                }
            },
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            parts.forEachIndexed { index, part ->
                Surface(modifier = Modifier.fillMaxWidth(), shape = AppShapes.groupedItem(index, parts.size),
                    color = MaterialTheme.colorScheme.surfaceContainer) {
                    SelectionContainer {
                        Text(com.locusable.admh.ui.components.searchHighlight(part.text), Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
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
    var limit by remember(topic.id,day) { mutableIntStateOf(10) }
    var groups by remember(topic.id,day) { mutableStateOf<List<List<MemorySegment>>>(emptyList()) }
    var failed by remember(topic.id,day) { mutableStateOf(false) }
    var loading by remember(topic.id,day) { mutableStateOf(false) }
    var more by remember(topic.id,day) { mutableStateOf(false) }
    var retry by remember(topic.id,day) { mutableIntStateOf(0) }
    val speakerRecognition = com.locusable.admh.ui.settings.rememberSpeakerRecognitionEnabled()
    var loadedKey by remember(topic.id, day) { mutableStateOf<List<Any>?>(null) }
    val memoryRevision by MemoryStore.changes.collectAsState()
    LaunchedEffect(expanded,topic.revision,limit,retry,memoryRevision,day,hideShort) {
        if(!expanded) return@LaunchedEffect
        val requestKey = listOf(topic.revision, limit, retry, memoryRevision, hideShort)
        if (loadedKey == requestKey) return@LaunchedEffect
        loading=true
        try {
            val result=MemoryTopics.sources(context,topic.id,limit+1,day)
            val prepared = withContext(Dispatchers.Default) {
                memoryTranscriptGroups(result.take(limit).filter {
                    com.locusable.admh.domain.text.hasTranscriptContent(it.text) &&
                        (!hideShort || !isSingleCharacterMemory(it.text))
                })
            }
            more=result.size>limit
            groups=prepared
            loadedKey=requestKey
            failed=false
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) { failed=true }
        finally { loading=false }
    }
    Card(Modifier.fillMaxWidth(),shape=AppShapes.container,
        colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)) {
        val action = appText(if (expanded) R.string.memory_topic_collapse else R.string.memory_topic_sources)
        Row(Modifier.fillMaxWidth().disclosureClick(action) { expanded = !expanded }
            .padding(com.locusable.admh.ui.components.CollectionCardPadding), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val sameDay = memoryTime(topic.startedAt, "yyyy-MM-dd") == memoryTime(topic.endedAt, "yyyy-MM-dd")
                Text(memoryTime(topic.startedAt, "MM-dd HH:mm") + "–" +
                    memoryTime(topic.endedAt, if (sameDay) "HH:mm" else "MM-dd HH:mm"),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(com.locusable.admh.ui.components.searchHighlight(topic.displayTitle.ifBlank { appText(R.string.memory_topic_untitled) }), style = MaterialTheme.typography.titleMedium)
            }
            Box(Modifier.rotate(if (expanded) 90f else 0f)) {
                com.locusable.admh.ui.common.AppIcon(R.drawable.ic_chevron)
            }
        }
        if (topic.summary.isNotBlank()) SelectionContainer {
            Text(com.locusable.admh.ui.components.searchHighlight(topic.summary), Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (expanded) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (failed) com.locusable.admh.ui.components.AppErrorState(appText(R.string.read_failed)) { retry++ }
                groups.forEach { parts ->
                    key(parts.first().id) {
                        MemoryTranscriptContent(parts.first(), parts = parts, speakerRecognition = speakerRecognition)
                    }
                }
                if (more) OutlinedButton(onClick = { limit += 10 }, enabled = !loading, modifier = Modifier.fillMaxWidth()) {
                    Text(appText(R.string.memory_load_more))
                }
            }
        }

    }
}
