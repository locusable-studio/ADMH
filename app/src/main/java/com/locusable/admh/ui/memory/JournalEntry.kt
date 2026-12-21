package com.locusable.admh.ui.memory

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.*
import com.locusable.admh.location.JournalPlaces
import com.locusable.admh.location.PlaceHistory
import com.locusable.admh.ui.components.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.CancellationException
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.parser.MarkdownParser

internal fun String.displayJournalText() = plainJournalText()

private val literalMarkdown = setOf(
    MarkdownElementTypes.CODE_SPAN, MarkdownElementTypes.CODE_FENCE, MarkdownElementTypes.CODE_BLOCK,
    MarkdownElementTypes.LINK_DESTINATION, MarkdownElementTypes.LINK_DEFINITION, MarkdownElementTypes.LINK_LABEL,
    MarkdownElementTypes.AUTOLINK, GFMTokenTypes.GFM_AUTOLINK,
)

internal fun String.summaryDisplay(pages: List<JournalPage>): String {
    if (pages.isEmpty() && "[[" !in this) return this
    val root = MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(this)
    val source = this
    fun ASTNode.raw() = source.substring(startOffset, endOffset)
    val definitions = mutableSetOf<String>()
    fun collectLabels(node: ASTNode) {
        if (node.type == MarkdownElementTypes.LINK_DEFINITION) {
            node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_LABEL }?.let { definitions.add(it.raw().lowercase()) }
        } else node.children.forEach(::collectLabels)
    }
    collectLabels(root)
    return buildString {
        var start = 0
        fun visit(node: ASTNode) {
            if (node.type == MarkdownElementTypes.SHORT_REFERENCE_LINK) {
                val label = node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_LABEL }?.raw() ?: return
                if (label.lowercase() !in definitions || (source.getOrNull(node.startOffset - 1) == '[' &&
                        source.getOrNull(node.endOffset) == ']')) return
                append(source.substring(start, node.startOffset).journalDisplay(pages).text)
                val visible = label.journalDisplay(pages).text
                if (visible == label) append(node.raw()) else append(visible).append(label)
                start = node.endOffset
            } else if (node.type in literalMarkdown) {
                append(source.substring(start, node.startOffset).journalDisplay(pages).text)
                append(source, node.startOffset, node.endOffset)
                start = node.endOffset
            } else node.children.forEach(::visit)
        }
        visit(root)
        append(source.substring(start).journalDisplay(pages).text)
    }
}

internal data class JournalDisplay(val text: String, val links: List<AnnotatedString.Range<String>> = emptyList()) {
    fun linked(styled: AnnotatedString, styles: TextLinkStyles, go: (String) -> Unit): AnnotatedString {
        if (links.isEmpty()) return styled
        return buildAnnotatedString {
            append(styled)
            for (link in links) {
                addLink(LinkAnnotation.Clickable(link.item, styles) { go("page/" + link.item) }, link.start, link.end)
            }
        }
    }
}

internal fun String.journalDisplay(pages: List<JournalPage>): JournalDisplay {
    if (isEmpty() || (pages.isEmpty() && "[[" !in this)) return JournalDisplay(this)
    val links = mutableListOf<AnnotatedString.Range<String>>()
    val text = journalText(pages) { id, start, end -> links.add(AnnotatedString.Range(id, start, end)) }
    return JournalDisplay(text, links)
}

internal data class JournalPreview(
    val pages: List<JournalPage>, val title: JournalDisplay, val body: JournalDisplay,
) {
    fun excerpt(term: String, fact: String?): String {
        val description = body.text.takeUnless { it == title.text }.orEmpty()
        if (term.isBlank() || title.text.contains(term,true) || description.contains(term,true)) return description
        if (fact != null) return appText(R.string.j_fact_match, previewText(fact.displayJournalText(),term))
        val name = pages.asSequence().flatMap { sequenceOf(it.name) + it.aliases.asSequence() }
            .firstOrNull { it.contains(term,true) } ?: return description
        return appText(R.string.j_page_match, name)
    }
}

internal fun JournalBlock.preview(pagesById: Map<String, JournalPage>, showBody: Boolean = true): JournalPreview {
    val linked = pages.mapNotNull(pagesById::get)
    return JournalPreview(linked, title.journalDisplay(linked), if (showBody) body.journalDisplay(linked) else JournalDisplay(""))
}

@Composable
private fun linkedText(text: String, links: List<JournalPage>, go: (String) -> Unit): AnnotatedString =
    linkedText(remember(text, links) { text.journalDisplay(links) }, go)

@Composable
private fun linkedText(display: JournalDisplay, go: (String) -> Unit): AnnotatedString {
    val color = MaterialTheme.colorScheme.primary
    val styled = searchHighlight(display.text)
    if (display.links.isEmpty()) return styled
    return remember(styled, display, color, go) {
        display.linked(styled, TextLinkStyles(SpanStyle(color = color, fontWeight = FontWeight.SemiBold,
            textDecoration = TextDecoration.Underline)), go)
    }
}

@Composable
internal fun EntityText(
    text: AnnotatedString, modifier: Modifier = Modifier, style: TextStyle,
    maxLines: Int = Int.MAX_VALUE, overflow: TextOverflow = TextOverflow.Clip,
    onTextLayout: (TextLayoutResult) -> Unit = {},
) {
    val content = @Composable {
        Text(text, modifier, style = style, maxLines = maxLines, overflow = overflow, onTextLayout = onTextLayout)
    }
    if (!text.hasLinkAnnotations(0, text.length)) {
        content()
        return
    }
    // Keep inline links within their text ranges without shrinking the surrounding row's controls.
    val current = LocalViewConfiguration.current
    val linkConfiguration = remember(current) {
        object : ViewConfiguration by current {
            override val minimumTouchTargetSize = DpSize.Zero
        }
    }
    CompositionLocalProvider(LocalViewConfiguration provides linkConfiguration, content = content)
}

internal fun List<JournalPage>.outsidePreview(
    title: AnnotatedString, body: AnnotatedString, bodyEnd: Int,
): List<JournalPage> {
    if (isEmpty()) return this
    val visible = (title.getLinkAnnotations(0, title.length) +
        body.getLinkAnnotations(0, body.length).filter { it.end <= bodyEnd })
        .mapNotNull { (it.item as? LinkAnnotation.Clickable)?.tag }.toSet()
    return filterNot { it.id in visible }
}

private val topicLineHeight = 24.sp
private val topicTitlePadding = 12.dp

@Composable
private fun topicControlInset(root: Boolean) = if (root) 0.dp else with(LocalDensity.current) {
    (topicTitlePadding + topicLineHeight.toDp() / 2 - 24.dp).coerceAtLeast(0.dp)
}

@Composable
private fun Modifier.topicBranch(entry: JournalItem, collapsed: Boolean): Modifier {
    val color = MaterialTheme.colorScheme.primary
    val line = color.copy(alpha = .22f)
    val dot = color.copy(alpha = .76f)
    val density = LocalDensity.current
    val centerY = 24.dp + topicControlInset(root = false)
    val windowWidth = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width
    val maxDepth = if (windowWidth <= with(density) { 370.dp.roundToPx() } || density.fontScale > 1.2f) 3 else 6
    val level = entry.depth.coerceAtMost(maxDepth)
    return drawBehind {
        fun x(depth: Int): Float {
            val start = (6 + (depth - 1) * 18).dp.toPx()
            return if (layoutDirection == LayoutDirection.Rtl) size.width - start else start
        }
        fun segment(x: Float, start: Float, end: Float) {
            if (end > start) drawLine(line, Offset(x, start), Offset(x, end), 1.dp.toPx())
        }
        entry.continuing.forEach { if (it < level) segment(x(it), 0f, size.height) }
        val center = Offset(x(level), centerY.toPx())
        val gap = 8.dp.toPx()
        if (!entry.first) segment(center.x, 0f, center.y - gap)
        if (!entry.last) segment(center.x, center.y + gap, size.height)
        if (collapsed) drawCircle(dot, 3.75.dp.toPx(), center, style = Stroke(1.5.dp.toPx()))
        else drawCircle(dot, 4.5.dp.toPx(), center)
    }.padding(start = (23 + (level - 1) * 18).dp)
}

@Composable
private fun EntryTitle(block: JournalBlock, title: AnnotatedString, style: TextStyle, root: Boolean) {
    val palette = MaterialTheme.colorScheme
    val task = block.kind == "todo"
    Row(Modifier.fillMaxWidth().heightIn(min = if (root) 36.dp else 48.dp),
        verticalAlignment = if (root) Alignment.CenterVertically else Alignment.Top) {
        if (task) {
            val toggle = LocalTaskToggle.current
            val label = stringResource(if (block.done) R.string.j_task_reopen else R.string.j_task_mark, block.title.displayJournalText())
            Checkbox(
                checked = block.done,
                onCheckedChange = toggle?.let { action -> { action(block.id,block.revision,block.done) } },
                modifier = Modifier.padding(top = topicControlInset(root)).size(48.dp).semantics { contentDescription = label },
            )
        }
        EntityText(title,
            modifier = Modifier.weight(1f).padding(vertical = if (root) 5.dp else topicTitlePadding)
                .then(if (root) Modifier.semantics { heading() } else Modifier),
            style = style.copy(
                color = when {
                    task && block.done -> palette.onSurfaceVariant
                    task -> palette.primary
                    else -> palette.onSurface
                },
                textDecoration = if (task && block.done) TextDecoration.LineThrough else style.textDecoration))
    }
}

@Composable
private fun TopicToggle(folded: Boolean, root: Boolean, onToggle: () -> Unit) {
    val palette = MaterialTheme.colorScheme
    val angle by animateFloatAsState(if (folded) 0f else 180f, tween(180), label = "journalChevron")
    val state = stringResource(if (folded) R.string.j_collapsed else R.string.j_expanded)
    IconButton(onToggle, Modifier.padding(top = topicControlInset(root)).size(48.dp).semantics { stateDescription = state }) {
        val icon = if (root) Modifier.size(32.dp).background(palette.surfaceContainerLow, CircleShape).padding(6.dp)
            else Modifier.size(17.dp)
        Icon(painterResource(R.drawable.ic_expand), stringResource(R.string.j_open), icon.rotate(angle),
            tint = if (root) palette.primary else palette.onSurfaceVariant)
    }
}

@Composable
private fun JournalLinkCounts.label(): String = listOfNotNull(
    if (earlier > 0) stringResource(R.string.j_earlier_count, earlier) else null,
    if (simultaneous > 0) stringResource(R.string.j_simultaneous_count, simultaneous) else null,
    if (later > 0) stringResource(R.string.j_later_count, later) else null,
).joinToString(" · ")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EntryMetadata(
    entry: JournalItem, categories: List<JournalCategory>, linkLabel: String,
    openCategory: (JournalCategory) -> Unit, modifier: Modifier = Modifier,
) {
    val root = entry.depth == 0
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodySmall.copy(lineHeight = 20.sp, fontFeatureSettings = "tnum")
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(if (root) 9.dp else 8.dp),
        itemVerticalAlignment = Alignment.CenterVertically) {
        val textAlignment = if (categories.isEmpty()) Modifier.alignByBaseline() else Modifier
        if (root) Text(formatClock(entry.block.at), textAlignment, style = style, color = colors.onSurfaceVariant)
        for (category in categories) CategorySymbol(category, openCategory)
        if (root && entry.children > 0) {
            val count = pluralStringResource(R.plurals.j_topics, entry.children, entry.children)
            Text("·  " + count, textAlignment, style = style, color = colors.primary)
        }
        if (linkLabel.isNotEmpty()) Text(linkLabel, textAlignment, style = style, color = colors.primary)
    }
}

@Composable
internal fun JournalRow(
    entry: JournalItem, pages: Map<String, JournalPage>, go: (String) -> Unit, collapsed: Boolean, onToggle: () -> Unit,
    belowCalendar: Boolean = false, linkCounts: JournalLinkCounts? = null,
    categories: List<JournalCategory> = emptyList(),
) {
    val block = entry.block
    val root = entry.depth == 0
    val palette = MaterialTheme.colorScheme
    val folded = entry.expandable && collapsed
    val showBody = root || !folded
    val preview = remember(block, pages, showBody) { block.preview(pages, showBody) }
    val links = preview.pages
    val title = linkedText(preview.title, go)
    val titleStyle = if (root) MaterialTheme.typography.titleLarge
        else MaterialTheme.typography.titleSmall.copy(lineHeight = topicLineHeight, fontWeight = FontWeight.Medium)
    val inset = if (block.kind == "todo") 48.dp else 0.dp
    val linkLabel = linkCounts?.label().orEmpty()
    val openCategory: (JournalCategory) -> Unit = { go("block/${block.id}?category=${it.id}") }
    val spacing = when {
        !root -> Modifier.topicBranch(entry, folded).animateContentSize(tween(180))
        belowCalendar -> Modifier.padding(top = 8.dp)
        else -> Modifier.padding(top = 12.dp).drawBehind {
            drawLine(palette.outlineVariant.copy(alpha = .52f), Offset.Zero, Offset(size.width, 0f), 1f)
        }.padding(top = 12.dp)
    }
    Column(Modifier.fillMaxWidth().then(spacing).rowClick { go("block/" + block.id) }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = if (root) Alignment.CenterVertically else Alignment.Top) {
            Column(Modifier.weight(1f)) {
                if (root) EntryMetadata(entry, categories, linkLabel, openCategory, Modifier.fillMaxWidth())
                EntryTitle(block, title, titleStyle, root)
                if (!root && (linkLabel.isNotEmpty() || categories.isNotEmpty())) {
                    EntryMetadata(entry, categories, linkLabel, openCategory, Modifier.padding(start = inset, bottom = 6.dp))
                }
            }
            if (entry.expandable) TopicToggle(folded, root, onToggle)
        }
        if (showBody) {
            val body = linkedText(preview.body, go)
            var remaining by remember(preview) { mutableStateOf(links.outsidePreview(title, body, body.length)) }
            if (body.isNotBlank() && body.text != title.text) {
                val modifier = Modifier.fillMaxWidth().padding(start = inset, bottom = if (root) 0.dp else 7.dp)
                val style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 23.sp,
                    color = palette.onSurfaceVariant)
                val maxLines = if (root) 3 else Int.MAX_VALUE
                if (preview.body.links.isEmpty() && body.spanStyles.isEmpty()) {
                    Text(body.text, modifier, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
                } else {
                    EntityText(body, modifier, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
                        onTextLayout = { layout ->
                            if (root && preview.body.links.isNotEmpty()) {
                                val end = layout.getLineEnd(layout.lineCount - 1, visibleEnd = true)
                                remaining = links.outsidePreview(title, body, end)
                            }
                        })
                }
            }
            if (remaining.isNotEmpty()) PagePills(remaining, go, Modifier.padding(start = inset))
            if (root && entry.expandable && !folded) Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
internal fun JournalSourcesAction(sourceCount: Int, openSources: () -> Unit) {
    val label = appText(R.string.j_raw)
    val count = sourceCount.toString()
    val description = pluralStringResource(R.plurals.j_transcript_count, sourceCount, sourceCount)
    val measurer = rememberTextMeasurer()
    val textWidth = measurer.measure(label, MaterialTheme.typography.labelLarge).size.width +
        measurer.measure(count, MaterialTheme.typography.labelMedium).size.width
    BoxWithConstraints {
        val compact = maxWidth < 44.dp + with(LocalDensity.current) { textWidth.toDp() }
        TextButton(openSources, Modifier.semantics { stateDescription = description },
            contentPadding = PaddingValues(horizontal = 8.dp)) {
            Icon(painterResource(R.drawable.ic_text_quote), if (compact) label else null, Modifier.size(17.dp))
            Spacer(Modifier.width(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (!compact) Text(label, Modifier.alignByBaseline(), maxLines = 1)
                Text(count, Modifier.alignByBaseline(), style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}

@Composable
private fun RecordingPlaceLabel(block: JournalBlock) {
    val context = LocalContext.current
    val history = remember(context) { PlaceHistory.get(context) }
    val changes by history.changes.collectAsState()
    val zh = com.locusable.admh.AppLanguage.locale().language == "zh"
    val nearby by produceState("", block.id, block.revision, changes, zh) {
        value = try {
            JournalPlaces.forEntry(context, block.id).map {
                it.label(zh) ?: "${it.point.lat / 100.0}°, ${it.point.lon / 100.0}°"
            }.distinct().let { names ->
                names.filterNot { name -> names.any { it != name && it.startsWith(name) } }.joinToString(" / ")
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { "" }
    }
    if (nearby.isNotEmpty()) JournalMeta(appText(R.string.j_recorded_near, nearby))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun JournalDetail(
    block: JournalBlock, parentTitle: String?, links: List<JournalPage>, inTimeline: Boolean, go: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val inset = if (block.kind == "todo") 48.dp else 0.dp
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        EntryTitle(block, linkedText(block.title, links, go), MaterialTheme.typography.headlineSmall, root = true)
        FlowRow(Modifier.fillMaxWidth().padding(start = inset).heightIn(min = if (inTimeline) 0.dp else 48.dp).wrapContentHeight(),
            horizontalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            if (!inTimeline) JournalMeta(formatDayTime(block.at, dot = true))
            RecordingPlaceLabel(block)
            if (block.parent != null && parentTitle != null) {
                Row(Modifier.rowClick(label = appText(R.string.j_parent)) { go("block/" + block.parent) }
                    .heightIn(min = 48.dp).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(painterResource(R.drawable.ic_corner_down_right), null, Modifier.size(15.dp).rotate(180f),
                        tint = colors.primary)
                    Text(parentTitle, color = colors.primary, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (!inTimeline) JournalEntryBody(block, links, go, Modifier.padding(start = inset, top = 2.dp))
    }
}

@Composable
internal fun JournalEntryBody(block: JournalBlock, links: List<JournalPage>, go: (String) -> Unit,
    modifier: Modifier = Modifier) {
    if (block.body.isBlank()) return
    EntityText(linkedText(block.body, links, go), modifier.fillMaxWidth(),
        style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 25.sp, color = MaterialTheme.colorScheme.onSurface))
}

@Composable
internal fun JournalTopicsHeading(count: Int, folded: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(pluralStringResource(R.plurals.j_topics, count, count),
            Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        TopicToggle(folded, root = true, onToggle)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PagePills(pages: List<JournalPage>, go: (String) -> Unit, modifier: Modifier = Modifier) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (page in pages) AppPill(page.name) { go("page/" + page.id) }
    }
}

@Composable
internal fun JournalReference(title: String, date: String, time: String, onClick: () -> Unit) {
    val typography = MaterialTheme.typography
    val measurer = rememberTextMeasurer()
    val dateWidth = with(LocalDensity.current) {
        maxOf(64.dp * fontScale.coerceAtLeast(1f),
            measurer.measure(date, typography.bodySmall, softWrap = false).size.width.toDp(),
            measurer.measure(time, typography.bodySmall, softWrap = false).size.width.toDp())
    }
    BoxWithConstraints(Modifier.fillMaxWidth().rowClick(onClick = onClick).heightIn(min = 54.dp).padding(vertical = 8.dp)) {
        val stacked = maxWidth < dateWidth + 40.dp + with(LocalDensity.current) { typography.bodyMedium.fontSize.toDp() * 10 }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!stacked) Column(Modifier.width(dateWidth)) {
                JournalMeta(date)
                JournalMeta(time)
            }
            Column(Modifier.weight(1f)) {
                if (stacked) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    JournalMeta(date, Modifier.alignByBaseline())
                    JournalMeta(time, Modifier.alignByBaseline())
                }
                Text(searchHighlight(title), style = typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
