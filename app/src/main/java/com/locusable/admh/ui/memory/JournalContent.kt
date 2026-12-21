package com.locusable.admh.ui.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.memory.DailySummary
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.text.isLowInformationTranscript
import com.locusable.admh.ui.components.AppPill
import com.locusable.admh.ui.components.AppShapes
import com.locusable.admh.ui.components.LocalSearchQuery
import com.locusable.admh.ui.components.rowClick
import com.locusable.admh.ui.components.rowFeedback
import com.locusable.admh.ui.components.searchHighlight
import com.locusable.admh.ui.assistant.imageCaption
import com.mikepenz.markdown.annotator.DefaultAnnotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.model.markdownAnnotator
import org.intellij.markdown.MarkdownElementTypes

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

internal fun Modifier.bubbleWidth(self: Boolean): Modifier =
    fillMaxWidth(.88f)
        .wrapContentWidth(if (self) Alignment.End else Alignment.Start)
        .widthIn(max = 480.dp)

@Composable
internal fun MessageBubble(
    self: Boolean,
    modifier: Modifier = Modifier,
    interaction: MutableInteractionSource? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = if (self) AppShapes.outgoingBubble else AppShapes.incomingBubble
    val background = if (self) colors.primaryContainer else colors.surfaceContainerLow
    CompositionLocalProvider(LocalContentColor provides if (self) colors.onPrimaryContainer else colors.onSurface) {
        Column(modifier.background(background, shape)
            .then(if (interaction != null) Modifier.rowFeedback(interaction, shape) else Modifier)
            .padding(horizontal = 15.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp), content = content)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TranscriptRow(
    segment: MemorySegment, links: List<Pair<String, String>>, showTags: Boolean,
    includeDate: Boolean, markLowInfo: Boolean, sourceBlock: String?,
    display: TranscriptDisplay = TranscriptDisplay(segment.text), go: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val self = segment.speakerIsSelf && segment.speaker.status == "matched"
    val side = if (self) Alignment.End else Alignment.Start
    val singleLink = links.singleOrNull()?.takeIf { sourceBlock == null }
    val interaction = remember { MutableInteractionSource() }
    val action = if (singleLink == null) Modifier else Modifier.clickable(
        interactionSource = interaction, indication = null,
        onClickLabel = appText(R.string.j_open_entry), role = Role.Button,
    ) { go("block/" + singleLink.first) }

    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalAlignment = side) {
        Column(Modifier.bubbleWidth(self).then(action),
            horizontalAlignment = side, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            TranscriptHeader(formatTranscriptTime(segment.startedAt, includeDate), self, singleLink != null) {
                if (markLowInfo && isLowInformationTranscript(segment.text)) {
                    Text(appText(R.string.j_low_info_tag), style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant)
                }
                if (showTags) segment.audioTags?.let { AudioTagLabels(it) }
            }
            MessageBubble(self, interaction = if (singleLink != null) interaction else null) {
                val name = SpanStyle(color = if (self) colors.onPrimaryContainer else colors.primary,
                    fontWeight = FontWeight.SemiBold, textDecoration = TextDecoration.Underline)
                val hint = SpanStyle(color = LocalContentColor.current.copy(alpha = .72f),
                    fontSize = MaterialTheme.typography.bodySmall.fontSize, fontWeight = FontWeight.Normal)
                val styled = searchHighlight(display.text, transcript = true)
                val annotated = remember(display, styled, name, hint, go) { display.linked(styled, name, hint, go) }
                EntityText(annotated,
                    style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph))
                if (links.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, side)) {
                    links.forEach { (key, name) ->
                        if (key != sourceBlock) AppPill(name, containerColor = colors.surface) {
                            go("block/$key")
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TranscriptHeader(time: String, self: Boolean, linked: Boolean, labels: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val side = if (self) Alignment.End else Alignment.Start
    Row(Modifier.padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(Modifier.weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(8.dp, side),
            verticalArrangement = Arrangement.spacedBy(2.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            if (self) labels()
            Text(if (self) time + "  " + appText(R.string.speaker_me) else time,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                fontWeight = if (self) FontWeight.SemiBold else FontWeight.Medium,
                color = if (self) colors.primary else colors.onSurfaceVariant)
            if (!self) labels()
        }
        if (linked) Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(16.dp),
            tint = colors.onSurfaceVariant)
    }
}

internal fun summaryPreview(source: String): AnnotatedString {
    val line = source.replace(whitespace, " ").trim()
    if (line.none { it in "*_`~[<\\" }) return AnnotatedString(line)
    val settings = DefaultAnnotatorSettings(
        linkTextSpanStyle = TextLinkStyles(),
        codeSpanStyle = SpanStyle(fontFamily = FontFamily.Monospace),
        annotator = markdownAnnotator { content, node ->
            if (node.type != MarkdownElementTypes.IMAGE) false else {
                append(node.imageCaption(content))
                true
            }
        },
    )
    val styled = line.buildMarkdownAnnotatedString(TextStyle.Default, settings)
    return if (styled.isBlank()) AnnotatedString(previewText(source, "", markdown = true))
        else AnnotatedString(styled.text, styled.spanStyles)
}

@Composable
private fun highlightedPreview(text: AnnotatedString): AnnotatedString {
    val highlights = searchHighlight(text.text)
    return AnnotatedString(text.text, text.spanStyles + highlights.spanStyles)
}

@Composable
internal fun JournalSummaryRow(summary: DailySummary, archived: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val title = remember(summary.title) { summaryPreview(summary.title) }
    val excerpt = remember(summary) {
        if (summary.abstract.isBlank()) AnnotatedString(previewText(summary.body, "", markdown = true))
        else summaryPreview(summary.abstract)
    }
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
            Text(appText(if (archived) R.string.j_snapshot else R.string.memory_daily_summary), Modifier.weight(1f), color = colors.primary,
                style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
            Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp), tint = colors.primary)
        }
        if (title.isNotBlank()) {
            Text(highlightedPreview(title), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium, color = colors.onSurface,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (excerpt.isNotBlank() && excerpt.text != title.text) {
            Text(highlightedPreview(excerpt), style = MaterialTheme.typography.bodySmall,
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

@Composable
internal fun PageRow(name: String, count: Int, description: String, onClick: () -> Unit) {
    JournalPreviewRow(name, pluralStringResource(R.plurals.j_count, count, count), description, onClick)
}

@Composable
internal fun JournalPreviewRow(name: String, metadata: String, description: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().rowClick(onClick = onClick).heightIn(min = 48.dp).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(searchHighlight(name), Modifier.padding(end = 12.dp).alignByBaseline(), style = MaterialTheme.typography.titleMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            JournalMeta(metadata, Modifier.alignByBaseline())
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
    Column(Modifier.fillMaxWidth().rowClick(onClick = onClick).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(appText(if (user) R.string.speaker_me else R.string.j_assistant), Modifier.alignByBaseline(),
                style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                color = if (user) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            JournalMeta(time, Modifier.alignByBaseline())
        }
        Text(searchHighlight(preview), style = MaterialTheme.typography.bodyMedium,
            maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}
