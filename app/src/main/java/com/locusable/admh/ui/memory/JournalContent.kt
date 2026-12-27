package com.locusable.admh.ui.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.memory.DailySummary
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.text.isLowInformationTranscript
import com.locusable.admh.ui.components.AppDropdownArrow
import com.locusable.admh.ui.components.AppShapes
import com.locusable.admh.ui.components.LocalSearchQuery
import com.locusable.admh.ui.components.rowClick
import com.locusable.admh.ui.components.searchHighlight
import com.locusable.admh.ui.theme.panel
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
internal fun JournalMeta(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun JournalListMeta(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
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
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = if (self) AppShapes.outgoingBubble else AppShapes.incomingBubble
    val background = if (self) colors.primaryContainer else colors.panel
    CompositionLocalProvider(LocalContentColor provides if (self) colors.onPrimaryContainer else colors.onSurface) {
        Column(modifier.background(background, shape).padding(horizontal = 15.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp), content = content)
    }
}

@Composable
internal fun TranscriptRow(
    segment: MemorySegment, links: List<Pair<String, String>>, showTags: Boolean,
    includeDate: Boolean, markLowInfo: Boolean, sourceBlock: String?,
    display: TranscriptDisplay = TranscriptDisplay(segment.text), go: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val self = segment.speakerIsSelf && segment.speaker.status == "matched"
    val side = if (self) Alignment.End else Alignment.Start
    val references = if (sourceBlock == null) links else links.filterNot { it.first == sourceBlock }

    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalAlignment = side) {
        Column(Modifier.bubbleWidth(self),
            horizontalAlignment = side, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            TranscriptHeader(formatTranscriptTime(segment.startedAt, includeDate), self) {
                if (markLowInfo && isLowInformationTranscript(segment.text)) {
                    Text(appText(R.string.j_low_info_tag), style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant)
                }
                if (showTags) segment.audioTags?.let { AudioTagLabels(it) }
            }
            MessageBubble(self) {
                val name = entityLinkStyle(colors.primary)
                val hint = name.copy(color = LocalContentColor.current.copy(alpha = .72f),
                    fontSize = MaterialTheme.typography.bodySmall.fontSize, fontWeight = FontWeight.Normal)
                val styled = searchHighlight(display.text, transcript = true)
                val annotated = remember(display, styled, name, hint, go) { display.linked(styled, name, hint, go) }
                EntityText(annotated,
                    style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph))
            }
            if (references.isNotEmpty()) {
                TranscriptReferences(segment.id, references, self)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TranscriptHeader(time: String, self: Boolean, labels: @Composable () -> Unit) {
    val side = if (self) Alignment.End else Alignment.Start
    FlowRow(Modifier.padding(horizontal = 5.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, side),
        verticalArrangement = Arrangement.spacedBy(2.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        if (self) labels()
        JournalListMeta(if (self) time + "  " + appText(R.string.speaker_me) else time)
        if (!self) labels()
    }
}

@Composable
private fun TranscriptReferences(segmentId: String, links: List<Pair<String, String>>, self: Boolean) {
    val multiple = links.size > 1
    var expanded by rememberSaveable(segmentId, multiple) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val color = colors.onSurfaceVariant
    val style = MaterialTheme.typography.labelSmall
    val align = if (self) TextAlign.End else TextAlign.Start
    val toggle = if (!multiple) Modifier else Modifier
        .semantics { stateDescription = appText(if (expanded) R.string.j_expanded else R.string.j_collapsed) }
        .rowClick(role = Role.Button, label = appText(if (expanded) R.string.j_hide else R.string.j_expand)) {
            expanded = !expanded
        }
    Column(horizontalAlignment = if (self) Alignment.End else Alignment.Start) {
        Row(toggle.heightIn(min = if (multiple) 36.dp else 24.dp).padding(horizontal = 5.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(painterResource(R.drawable.ic_notebook_text), null, Modifier.size(16.dp),
                tint = if (multiple) colors.primary else color)
            Text(links.first().second, Modifier.weight(1f, fill = false), style = style, color = color,
                textAlign = align, maxLines = if (multiple && !expanded) 1 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis)
            if (multiple) {
                Text(if (expanded) appText(R.string.j_hide) else appText(R.string.j_reference_total, links.size),
                    style = style, color = colors.primary, fontWeight = FontWeight.Medium)
                AppDropdownArrow(expanded, size = 15.dp, tint = colors.primary)
            }
        }
        if (multiple && expanded) {
            Row(Modifier.padding(horizontal = 12.dp).height(IntrinsicSize.Min)) {
                val rail = colors.primary.copy(alpha = .28f)
                if (!self) VerticalDivider(color = rail)
                Column(Modifier.weight(1f, fill = false).padding(horizontal = 12.dp),
                    horizontalAlignment = if (self) Alignment.End else Alignment.Start,
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (i in 1 until links.size) Text(links[i].second, style = style, color = color, textAlign = align)
                }
                if (self) VerticalDivider(color = rail)
            }
        }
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
            .background(Brush.linearGradient(listOf(
                colors.primaryContainer.copy(alpha = .54f).compositeOver(colors.panel), colors.panel
            )), AppShapes.container)
            .border(1.dp, colors.primary.copy(alpha = .10f), AppShapes.container)
            .rowClick(shape = AppShapes.container, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 15.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(painterResource(R.drawable.ic_ai), null, Modifier.size(18.dp), tint = colors.primary)
            Text(appText(if (archived) R.string.j_snapshot else R.string.memory_daily_summary), Modifier.weight(1f), color = colors.primary,
                style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp), tint = colors.primary)
        }
        if (title.isNotBlank()) {
            Text(highlightedPreview(title), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge.copy(lineBreak = LineBreak.Heading), color = colors.onSurface,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (excerpt.isNotBlank() && excerpt.text != title.text) {
            Text(highlightedPreview(excerpt), style = MaterialTheme.typography.bodySmall.copy(fontSize = 14.sp, lineHeight = 22.sp),
                color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun PageRow(name: String, count: Int, description: String, index: Int = 0, total: Int = 0, onClick: () -> Unit) {
    JournalPreviewRow(name, pluralStringResource(R.plurals.j_count, count, count), description,
        wrapMetadata = true, groupIndex = index, groupSize = total, onClick = onClick)
}

@Composable
internal fun Modifier.groupedListRow(index: Int, total: Int, onClick: () -> Unit, dividerStart: Dp = 16.dp): Modifier {
    val shape = AppShapes.groupedItem(index, total, connected = true)
    val colors = MaterialTheme.colorScheme
    return fillMaxWidth().background(colors.panel, shape).drawBehind {
        if (index > 0) {
            val ltr = layoutDirection == LayoutDirection.Ltr
            val start = if (ltr) dividerStart else 16.dp
            val end = if (ltr) 16.dp else dividerStart
            val y = .5.dp.toPx()
            drawLine(colors.outlineVariant.copy(alpha = .65f), Offset(start.toPx(), y),
                Offset(size.width - end.toPx(), y), strokeWidth = 1.dp.toPx())
        }
    }.rowClick(shape = shape, onClick = onClick)
}

@Composable
internal fun JournalPreviewRow(
    name: String, metadata: String, description: String = "", maxTitleLines: Int = 2,
    subtopic: Boolean = false, wrapMetadata: Boolean = false, groupIndex: Int = 0, groupSize: Int = 0, onClick: () -> Unit,
) {
    val row = if (groupSize > 0) Modifier.groupedListRow(groupIndex, groupSize, onClick).padding(horizontal = 16.dp)
        else Modifier.fillMaxWidth().rowClick(onClick = onClick)
    Column(row.heightIn(min = 48.dp).padding(vertical = if (groupSize > 0) 14.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val title = if (wrapMetadata) Modifier else Modifier.weight(1f)
            val style = if (subtopic) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium
            Text(searchHighlight(name), title.padding(end = 12.dp).alignByBaseline(), style = style,
                maxLines = maxTitleLines, overflow = TextOverflow.Ellipsis)
            JournalListMeta(if (subtopic) metadata + " · " + appText(R.string.j_subtopic) else metadata,
                Modifier.alignByBaseline())
        }
        EntryExcerpt(description)
    }
}

@Composable
private fun EntryExcerpt(summary: String) {
    if (summary.isBlank()) return
    val query = LocalSearchQuery.current
    val preview = remember(summary, query) { previewText(summary, query) }
    Text(searchHighlight(preview), style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
        fontSize = 14.sp, lineHeight = 22.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun MessageResult(preview: String, user: Boolean, time: String, index: Int, total: Int, onClick: () -> Unit) {
    Column(Modifier.groupedListRow(index, total, onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(appText(if (user) R.string.speaker_me else R.string.j_assistant), Modifier.alignByBaseline(),
                style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                color = if (user) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            JournalListMeta(time, Modifier.alignByBaseline())
        }
        Text(searchHighlight(preview), style = MaterialTheme.typography.bodyMedium,
            maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}
