package com.locusable.admh.ui.memory

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
import kotlinx.coroutines.withContext

internal fun memoryTime(at: Long, pattern: String = "MM-dd HH:mm:ss"): String =
    Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern(pattern))

@Composable
internal fun MemoryTranscriptContent(memory: MemorySegment, showTime: Boolean = true, parts: List<MemorySegment> = listOf(memory),
    speakerRecognition: Boolean = com.locusable.admh.ui.settings.rememberSpeakerRecognitionEnabled(),
    flowZone: ZoneId? = null,
) {
    val showAudioTags = com.locusable.admh.data.settings.rememberShowAudioTags()
    Column(verticalArrangement = Arrangement.spacedBy(if (flowZone != null) 4.dp else 8.dp)) {
        val speakerLabel = if (!speakerRecognition) "" else when(memory.speaker.status) {
            "matched" -> memory.speakerName?.takeIf { it.isNotBlank() } ?: appText(R.string.speaker_unknown)
            "other", "unidentified" -> appText(R.string.speaker_unknown)
            "overlap" -> appText(R.string.speaker_overlap)
            else -> ""
        }
        if (showTime || (flowZone == null && speakerLabel.isNotBlank())) Text(
            buildAnnotatedString {
                if (showTime) append(
                    if (flowZone == null) memoryTime(memory.startedAt)
                    else Instant.ofEpochMilli(memory.startedAt).atZone(flowZone).format(DateTimeFormatter.ofPattern("HH:mm"))
                )
                if (speakerLabel.isNotBlank()) {
                    if (showTime) append(" · ")
                    if (memory.speaker.status == "matched" && !memory.speakerName.isNullOrBlank()) {
                        withStyle(SpanStyle(color = if (flowZone == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)) {
                            append(speakerLabel)
                        }
                    } else append(speakerLabel)
                }
            },
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            parts.forEach { part ->
                Box(Modifier.fillMaxWidth()) {
                    SelectionContainer(Modifier.padding(vertical = if (flowZone == null) 4.dp else 0.dp)) {
                        Column {
                            AudioTaggedTranscript(
                                text = com.locusable.admh.ui.components.searchHighlight(part.text),
                                tags = part.audioTags.takeIf { showAudioTags },
                                metadataAbove = flowZone != null,
                            )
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
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        MemoryTranscriptContent(parts.first(), parts = parts, speakerRecognition = speakerRecognition)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
internal fun MemorySummaryCard(title: String, summary: String, onOpen: () -> Unit,
    overline: String? = null,
    summaryMaxLines: Int = 3,
    containerColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.surfaceContainerLow,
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
    MemorySummaryCard(title, topic.summary, onOpen, overline = time, summaryMaxLines = 3)
}

@Composable
internal fun TopicTranscriptScreen(topic: MemoryTopic, hideShort: Boolean, day: MemoryDay?,
    title: String, time: String, onDismiss: () -> Unit) {
    val initialQuery = com.locusable.admh.ui.components.LocalSearchQuery.current
    var query by rememberSaveable(topic.id, day) { mutableStateOf(initialQuery) }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val back: () -> Unit = { focus.clearFocus(); onDismiss() }
    val context = LocalContext.current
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
CompositionLocalProvider(com.locusable.admh.ui.components.LocalSearchQuery provides query) {
com.locusable.admh.ui.settings.SettingsScaffold(onBack = back) { padding ->
    com.locusable.admh.ui.components.AppCollectionList(listState, padding, header = {
        com.locusable.admh.ui.settings.SettingsPageTitle(title, highlightVocabulary = true)
        com.locusable.admh.ui.components.AppSearchField(query, { query = it.take(300) }, appText(R.string.collection_search))
        Text(time, style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }) {
        if (topic.summary.isNotBlank()) {
            item(key = "topic-summary") {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = AppShapes.container,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Column(Modifier.padding(com.locusable.admh.ui.components.CollectionCardPadding),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(appText(R.string.memory_topic_summary), Modifier.semantics { heading() },
                            style = MaterialTheme.typography.titleSmall)
                        SelectionContainer {
                            Text(com.locusable.admh.ui.components.searchHighlight(topic.summary), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
        if (groups.isNotEmpty()) item(key = "transcript-heading") {
            Text(appText(R.string.memory_view_original), Modifier.padding(top = 4.dp).semantics { heading() },
                style = MaterialTheme.typography.titleSmall)
        }
        groups.forEach { parts ->
            item(key = parts.first().id, contentType = "transcript") {
                MemoryTranscriptCard(parts, speakerRecognition)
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
}
