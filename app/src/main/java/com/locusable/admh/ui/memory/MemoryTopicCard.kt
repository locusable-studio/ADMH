package com.locusable.admh.ui.memory

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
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
import com.locusable.admh.domain.memory.memoryTranscriptGroups
import com.locusable.admh.domain.memory.groupTranscriptTurns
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
internal fun MemoryTranscriptContent(memory: MemorySegment, parts: List<MemorySegment> = listOf(memory),
    speakerRecognition: Boolean = com.locusable.admh.ui.settings.rememberSpeakerRecognitionEnabled(),
    flowZone: ZoneId? = null,
    showAudioTags: Boolean = com.locusable.admh.data.settings.rememberShowAudioTags(),
    showDate: Boolean = false,
) {
    val fromUser = memory.isOwnSpeech()
    val speakerLabel = when {
        !speakerRecognition -> ""
        fromUser -> appText(R.string.speaker_me)
        memory.speaker.status == "overlap" -> appText(R.string.speaker_overlap)
        else -> ""
    }
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (fromUser) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val timestamp = if (flowZone == null) memoryTime(memory.startedAt)
            else Instant.ofEpochMilli(memory.startedAt).atZone(flowZone)
                .format(DateTimeFormatter.ofPattern(if (showDate) "MM-dd HH:mm" else "HH:mm"))
        val metadata = if (speakerLabel.isBlank()) timestamp else "$speakerLabel · $timestamp"
        Text(metadata, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        com.locusable.admh.ui.components.ConversationBubble(fromUser) {
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    parts.forEachIndexed { index, part ->
                        val previousTags = parts.getOrNull(index - 1)?.audioTags
                        AudioTaggedTranscript(
                            text = com.locusable.admh.ui.components.searchHighlight(part.text),
                            tags = part.audioTags.takeIf { showAudioTags && it != previousTags },
                            metadataAbove = true,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun MemorySummaryCard(title: String, summary: String, onOpen: () -> Unit,
    overline: String? = null,
    time: String? = null,
    summaryMaxLines: Int = 3,
    actionLabel: String = appText(R.string.memory_topic_sources),
    containerColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.surfaceContainerLow,
    contentColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface,
    hasSelfParticipation: Boolean = false,
    metadataLeading: (@Composable () -> Unit)? = null) {
    Card(Modifier.fillMaxWidth().disclosureClick(actionLabel, onOpen),
        shape = AppShapes.container,
        colors = CardDefaults.cardColors(containerColor = containerColor, contentColor = contentColor)) {
        Column(Modifier.padding(com.locusable.admh.ui.components.CollectionCardPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (overline != null || time != null || metadataLeading != null || hasSelfParticipation) {
                com.locusable.admh.ui.components.CollectionCardMetadata(overline, time,
                    contentColor.copy(alpha = .7f), hasSelfParticipation, leading = metadataLeading)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(com.locusable.admh.ui.components.searchHighlight(title), Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium)
                com.locusable.admh.ui.common.AppIcon(R.drawable.ic_chevron)
            }
            if (summary.isNotBlank()) Text(com.locusable.admh.ui.components.searchHighlight(summary),
                style = MaterialTheme.typography.bodyMedium, color = contentColor.copy(alpha = .75f),
                maxLines = summaryMaxLines, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun MemoryTopicCard(topic: MemoryTopic, hasSelfParticipation: Boolean = false, onOpen: () -> Unit) {
    val title = topic.displayTitle.ifBlank { appText(R.string.memory_topic_untitled) }
    val sameDay = memoryTime(topic.startedAt, "yyyy-MM-dd") == memoryTime(topic.endedAt, "yyyy-MM-dd")
    val pattern = if (sameDay) "HH:mm" else "MM-dd HH:mm"
    val start = memoryTime(topic.startedAt, pattern)
    val end = memoryTime(topic.endedAt, pattern)
    MemorySummaryCard(title, topic.displaySummary, onOpen, time = if (start == end) start else "$start–$end",
        hasSelfParticipation = hasSelfParticipation,
        metadataLeading = if (topic.needsReview) ({ TopicOrganizingBadge() }) else null)
}

@Composable
private fun TopicOrganizingBadge() {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
        Text(appText(R.string.memory_topic_organizing), Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall)
    }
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
    val showAudioTags = com.locusable.admh.data.settings.rememberShowAudioTags()
    val transcriptZone = day?.zone ?: ZoneId.systemDefault()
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
    LaunchedEffect(rows, hideShort, speakerRecognition, query) {
        preparing = true
        try {
            groups = withContext(Dispatchers.Default) {
                val utterances = memoryTranscriptGroups(rows.filter { com.locusable.admh.domain.text.hasTranscriptContent(it.text) })
                val turns = if (!speakerRecognition || query.isNotBlank()) utterances
                    else groupTranscriptTurns(utterances) { it.first() }.map { it.flatten() }
                if (!hideShort) turns else turns.mapNotNull { turn ->
                    turn.filterNot { isSingleCharacterMemory(it.text) }.takeIf { it.isNotEmpty() }
                }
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
    com.locusable.admh.ui.components.AppCollectionList(listState, padding, itemSpacing = 12.dp, header = {
        com.locusable.admh.ui.settings.SettingsPageTitle(title, highlightVocabulary = true)
        com.locusable.admh.ui.components.AppSearchField(query, { query = it.take(300) }, appText(R.string.collection_search))
    }) {
        item(key = "topic-time") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (topic.needsReview) TopicOrganizingBadge()
                    Text(time, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (topic.needsReview) Text(appText(R.string.memory_topic_organizing_hint),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (topic.displaySummary.isNotBlank()) {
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
                            Text(com.locusable.admh.ui.components.searchHighlight(topic.displaySummary), style = MaterialTheme.typography.bodyMedium)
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
                MemoryTranscriptContent(parts.first(), parts, speakerRecognition, transcriptZone,
                    showAudioTags, showDate = day == null)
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
