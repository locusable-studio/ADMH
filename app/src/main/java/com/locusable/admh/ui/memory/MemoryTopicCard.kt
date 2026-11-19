package com.locusable.admh.ui.memory

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.capture.*
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.memory.MemoryTopics
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.MemoryTopic
import com.locusable.admh.domain.memory.isSingleCharacterMemory
import com.locusable.admh.ui.components.AppShapes
import com.locusable.admh.ui.components.disclosureClick
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun memoryTime(at: Long, pattern: String = "MM-dd HH:mm:ss"): String =
    Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern(pattern))

@Composable
internal fun MemoryTranscriptContent(memory: MemorySegment, showTime: Boolean = true, parts: List<MemorySegment> = listOf(memory),
    speakerRecognition: Boolean = com.locusable.admh.ui.settings.rememberSpeakerRecognitionEnabled(),
    groupOffset: Int = 0, groupSize: Int = parts.size,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val speakerLabel = if (!speakerRecognition) "" else when(memory.speaker.status) {
            "matched" -> memory.speakerName?.takeIf { it.isNotBlank() } ?: appText(R.string.speaker_unknown)
            "other", "unidentified" -> appText(R.string.speaker_unknown)
            "overlap" -> appText(R.string.speaker_overlap)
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
                Surface(modifier = Modifier.fillMaxWidth(), shape = AppShapes.groupedItem(index + groupOffset, groupSize),
                    color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        part.audioTags?.label()?.takeIf { it.isNotBlank() }?.let { labels ->
                            Text(labels, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        SelectionContainer {
                            Text(com.locusable.admh.ui.components.searchHighlight(part.text), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MemoryTranscriptCard(parts: List<MemorySegment>,
    speakerRecognition: Boolean = com.locusable.admh.ui.settings.rememberSpeakerRecognitionEnabled()) {
    Card(Modifier.fillMaxWidth(), shape = AppShapes.container,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Box(Modifier.padding(com.locusable.admh.ui.components.CollectionCardPadding)) {
            MemoryTranscriptContent(parts.first(), parts = parts, speakerRecognition = speakerRecognition)
        }
    }
}

@Composable
internal fun MemorySummaryCard(title: String, summary: String, onOpen: () -> Unit,
    overline: String? = null,
    summaryMaxLines: Int = 3,
    containerColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.surface,
    contentColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface) {
    Card(Modifier.fillMaxWidth().disclosureClick(appText(R.string.memory_topic_sources), onOpen),
        shape = AppShapes.container,
        colors = CardDefaults.cardColors(containerColor = containerColor, contentColor = contentColor)) {
        Column(Modifier.padding(com.locusable.admh.ui.components.CollectionCardPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (!overline.isNullOrBlank()) Text(overline, style = MaterialTheme.typography.labelMedium,
                        color = contentColor.copy(alpha = .7f))
                    Text(com.locusable.admh.ui.components.searchHighlight(title),
                        style = MaterialTheme.typography.titleMedium)
                }
                com.locusable.admh.ui.common.AppIcon(R.drawable.ic_chevron)
            }
            if (summary.isNotBlank()) Text(com.locusable.admh.ui.components.searchHighlight(summary),
                style = MaterialTheme.typography.bodyMedium, color = contentColor.copy(alpha = .75f),
                maxLines = summaryMaxLines, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun MemoryTopicCard(topic: MemoryTopic, onOpen: () -> Unit) {
    val title = topic.displayTitle.ifBlank { appText(R.string.memory_topic_untitled) }
    val sameDay = memoryTime(topic.startedAt, "yyyy-MM-dd") == memoryTime(topic.endedAt, "yyyy-MM-dd")
    val time = memoryTime(topic.startedAt, "MM-dd HH:mm") + "–" + memoryTime(topic.endedAt, if (sameDay) "HH:mm" else "MM-dd HH:mm")
    MemorySummaryCard(title, topic.summary, onOpen, overline = time, summaryMaxLines = Int.MAX_VALUE)
}

@Composable
internal fun TopicTranscriptScreen(topic: MemoryTopic, hideShort: Boolean, day: MemoryDay?,
    title: String, time: String, onDismiss: () -> Unit) {
    var query by rememberSaveable(topic.id, day) { mutableStateOf("") }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val back: () -> Unit = { focus.clearFocus(); onDismiss() }
    val context = LocalContext.current
    val regroupScope = rememberCoroutineScope()
    var regrouping by remember(topic.id) { mutableStateOf(false) }
    var regroupFeedback by remember(topic.id) { mutableStateOf<Int?>(null) }
    var pages by remember(topic.id, day, query) { mutableIntStateOf(1) }
    var rows by remember(topic.id, day, query) { mutableStateOf<List<MemorySegment>>(emptyList()) }
    var groups by remember(topic.id, day, query) { mutableStateOf<List<List<MemorySegment>>>(emptyList()) }
    var failed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var more by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var loadedRevision by remember(topic.id, day, query) { mutableStateOf<Pair<Int, Long>?>(null) }
    val memoryRevision by MemoryStore.changes.collectAsState()
    val speakerRecognition = com.locusable.admh.ui.settings.rememberSpeakerRecognitionEnabled()
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(query) { listState.scrollToItem(0) }
    LaunchedEffect(topic.id, day, topic.revision, memoryRevision, query, pages, retry) {
        loading = true
        try {
            if (query.isNotBlank()) kotlinx.coroutines.delay(250)
            val revision = topic.revision to memoryRevision
            val page = loadTimelinePages(pages, 25, rows.lastOrNull(),
                reached = { a, b -> a.startedAt > b.startedAt || (a.startedAt == b.startedAt && a.id >= b.id) },
                initialRows = if (loadedRevision == revision) rows else emptyList()) { _, cursor ->
                MemoryTopics.sources(context, topic.id, 25, day, cursor, query.trim())
            }
            rows = page.rows
            more = page.hasMore
            loadedRevision = revision
            failed = false
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
        finally { loading = false }
    }
    var preparing by remember { mutableStateOf(true) }
    LaunchedEffect(rows, hideShort) {
        preparing = true
        try {
            groups = withContext(Dispatchers.Default) {
                memoryTranscriptGroups(rows.filter { com.locusable.admh.domain.text.hasTranscriptContent(it.text) &&
                    (!hideShort || !isSingleCharacterMemory(it.text)) })
            }
        } finally { preparing = false }
    }
    com.locusable.admh.ui.components.AutoPagination(listState,
        enabled = more && !loading && !preparing && !failed, pageKey = rows.lastOrNull()?.id) {
        loading = true
        pages = maxOf(pages, (rows.size + 24) / 25) + 1
    }
androidx.activity.compose.BackHandler(onBack = back)
com.locusable.admh.ui.settings.SettingsScaffold(bottomBar = {
    com.locusable.admh.ui.settings.SettingsBottomBack(appText(R.string.all_day_memory), back)
}) { padding ->
    com.locusable.admh.ui.components.AppCollectionList(listState, padding, header = {
        com.locusable.admh.ui.settings.SettingsPageTitle(title, actions = {
            if (topic.closed) TextButton(enabled = !regrouping, onClick = {
                regrouping = true
                regroupFeedback = null
                regroupScope.launch {
                    try {
                        val count = com.locusable.admh.application.memory.TopicRegrouping.regroup(context, topic)
                        if (count > 0) back() else regroupFeedback = R.string.memory_topic_regroup_no_split
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        regroupFeedback = R.string.memory_topic_regroup_failed
                    } finally {
                        regrouping = false
                    }
                }
            }) { Text(appText(if (regrouping) R.string.memory_topic_regroup_running else R.string.memory_topic_regroup)) }
        })
        regroupFeedback?.let { Text(appText(it), style = MaterialTheme.typography.bodySmall) }
        com.locusable.admh.ui.components.AppSearchField(query, { query = it.take(300) }, appText(R.string.collection_search))
        Text(time, style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }) {
        if (topic.summary.isNotBlank()) {
            item(key = "topic-summary") {
                SelectionContainer {
                    Text(topic.summary, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        groups.forEach { parts ->
            item(key = parts.first().id, contentType = "transcript") {
                CompositionLocalProvider(com.locusable.admh.ui.components.LocalSearchQuery provides query) {
                    MemoryTranscriptCard(parts, speakerRecognition)
                }
            }
        }
        if (failed) item(key = "error") {
            com.locusable.admh.ui.components.AppRetryButton { retry++ }
        }
        if (loading || preparing || more) item(key = "loading") {
            Box(Modifier.fillMaxWidth().height(32.dp), contentAlignment = Alignment.Center) {
                if (loading || preparing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        }
        if (!loading && !preparing && !failed && groups.isEmpty() && !more) item(key = "empty") {
            com.locusable.admh.ui.components.AppEmptyState(appText(if (query.isBlank()) R.string.collection_empty else R.string.no_results))
        }
    }
    }
}
