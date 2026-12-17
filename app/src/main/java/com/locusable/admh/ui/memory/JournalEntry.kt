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
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.*
import com.locusable.admh.ui.components.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun String.displayJournalText() = replace(Regex("""\[\[([^\[\]\n]+)]]"""),"$1")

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
    val source = displayJournalText()
    if (pages.isEmpty() || source.isEmpty()) return JournalDisplay(source)
    val hits = buildList {
        for (page in pages) for (name in listOf(page.name) + page.aliases) {
            var start = entityPosition(source, name)
            while (start >= 0) {
                add(AnnotatedString.Range(page, start, start + name.length))
                start = entityPosition(source, name, start + name.length)
            }
        }
    }.sortedWith(compareBy({ it.start }, { -it.end }))
    if (hits.isEmpty()) return JournalDisplay(source)
    val links = mutableListOf<AnnotatedString.Range<String>>()
    val text = buildString {
        var end = 0
        for (hit in hits) {
            if (hit.start < end) continue
            append(source, end, hit.start)
            val start = length
            append(hit.item.name)
            links.add(AnnotatedString.Range(hit.item.id, start, length))
            end = hit.end
        }
        append(source, end, source.length)
    }
    return JournalDisplay(text, links)
}

@Composable
private fun linkedText(text: String, links: List<JournalPage>, go: (String) -> Unit): AnnotatedString {
    val color = MaterialTheme.colorScheme.primary
    val display = remember(text, links) { text.journalDisplay(links) }
    val styled = searchHighlight(display.text)
    return remember(styled, display, color, go) {
        display.linked(styled, TextLinkStyles(SpanStyle(color = color, fontWeight = FontWeight.SemiBold,
            textDecoration = TextDecoration.Underline)), go)
    }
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

@Composable
private fun Modifier.topicBranch(entry: JournalItem, collapsed: Boolean): Modifier {
    val color = MaterialTheme.colorScheme.primary
    val line = color.copy(alpha = .22f)
    val dot = color.copy(alpha = .76f)
    val density = androidx.compose.ui.platform.LocalDensity.current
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
        val center = Offset(x(level), maxOf(24.dp.toPx(), 12.dp.toPx() + 12.sp.toPx()))
        val gap = 8.dp.toPx()
        if (!entry.first) segment(center.x, 0f, center.y - gap)
        if (!entry.last) segment(center.x, center.y + gap, size.height)
        if (collapsed) drawCircle(dot, 3.75.dp.toPx(), center, style = Stroke(1.5.dp.toPx()))
        else drawCircle(dot, 4.5.dp.toPx(), center)
    }.padding(start = (23 + (level - 1) * 18).dp)
}

private fun JournalBlock.costLabel(): String {
    if (kind != "ledger") return ""
    val amount = value.toBigDecimalOrNull()
    val sign = if (amount?.signum() == -1) R.string.j_spent else R.string.j_received
    return "    " + appText(sign) + (if (unit == "CNY") "¥" else unit + " ") +
        (amount?.abs()?.toPlainString() ?: value)
}

@Composable
private fun EntryTitle(block: JournalBlock, title: AnnotatedString, style: TextStyle, root: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var failed by remember(block.id) { mutableStateOf(false) }
    val palette = MaterialTheme.colorScheme
    val task = block.kind == "todo"
    Row(Modifier.fillMaxWidth().heightIn(min = if (root) 36.dp else 48.dp),
        verticalAlignment = if (root) Alignment.CenterVertically else Alignment.Top) {
        if (task) Checkbox(
            checked = block.done,
            onCheckedChange = {
                scope.launch {
                    failed = false
                    try { JournalStore.complete(context, block) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { failed = true }
                }
            },
            modifier = Modifier.size(48.dp).semantics {
                contentDescription = appText(if (block.done) R.string.j_completed else R.string.j_todo)
            },
        )
        Text(title, style = style,
            modifier = Modifier.weight(1f).padding(vertical = if (root) 5.dp else 12.dp)
                .then(if (root) Modifier.semantics { heading() } else Modifier),
            color = when {
                task && block.done -> palette.onSurfaceVariant
                task -> palette.primary
                else -> palette.onSurface
            },
            textDecoration = if (task && block.done) TextDecoration.LineThrough else null)
    }
    if (failed) Text(appText(R.string.save_failed), color = palette.error)
}

@Composable
private fun TopicToggle(folded: Boolean, root: Boolean, onToggle: () -> Unit) {
    val palette = MaterialTheme.colorScheme
    val angle by animateFloatAsState(if (folded) 0f else 180f, tween(180), label = "journalChevron")
    val state = appText(if (folded) R.string.j_collapsed else R.string.j_expanded)
    IconButton(onToggle, Modifier.size(48.dp).semantics { stateDescription = state }) {
        val icon = if (root) Modifier.size(32.dp).background(palette.surfaceContainerLow, CircleShape).padding(6.dp)
            else Modifier.size(17.dp)
        Icon(painterResource(R.drawable.ic_expand), appText(R.string.j_open), icon.rotate(angle),
            tint = if (root) palette.primary else palette.onSurfaceVariant)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun JournalRow(
    entry: JournalItem, pages: Map<String, JournalPage>, go: (String) -> Unit, collapsed: Boolean, onToggle: () -> Unit,
) {
    val block = entry.block
    val links = remember(block.pages, pages) { block.pages.mapNotNull(pages::get) }
    val title = linkedText(block.title, links, go)
    val root = entry.depth == 0
    val palette = MaterialTheme.colorScheme
    val folded = entry.expandable && collapsed
    val titleStyle = if (root) MaterialTheme.typography.titleLarge
        else MaterialTheme.typography.titleSmall.copy(lineHeight = 24.sp, fontWeight = FontWeight.Medium)
    val spacing = if (root) Modifier.padding(top = 26.dp)
        else Modifier.topicBranch(entry, folded).animateContentSize(tween(180))
    Column(Modifier.fillMaxWidth().then(spacing).rowClick { go("block/" + block.id) }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = if (root) Alignment.CenterVertically else Alignment.Top) {
            Column(Modifier.weight(1f)) {
                if (root) {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        Text(formatClock(block.at) + block.costLabel(),
                            style = MaterialTheme.typography.bodySmall, fontSize = 13.sp, lineHeight = 20.sp,
                            color = palette.onSurfaceVariant)
                        if (entry.children > 0) {
                            val count = androidx.compose.ui.res.pluralStringResource(R.plurals.j_topics, entry.children, entry.children)
                            Text("·  " + count, color = palette.primary, style = MaterialTheme.typography.labelMedium,
                                fontSize = 13.sp, lineHeight = 20.sp)
                        }
                    }
                }
                EntryTitle(block, title, titleStyle, root)
            }
            if (entry.expandable) TopicToggle(folded, root, onToggle)
        }
        if (root || !folded) {
            val inset = if (block.kind == "todo") 48.dp else 0.dp
            if (block.value.isNotEmpty() && !root && block.kind != "ledger")
                Text((block.value + " " + block.unit).trim(), Modifier.padding(start = inset),
                    style = MaterialTheme.typography.bodyMedium, color = palette.primary)
            val body = linkedText(block.body, links, go)
            var bodyEnd by remember(body.text) { mutableIntStateOf(body.length) }
            if (block.body.isNotBlank()) {
                Text(body,
                    Modifier.fillMaxWidth().padding(start = inset, bottom = if (root) 0.dp else 7.dp),
                    style = MaterialTheme.typography.bodyMedium, fontSize = 14.sp, lineHeight = 23.sp,
                    color = palette.onSurfaceVariant,
                    onTextLayout = { layout ->
                        if (root && links.isNotEmpty()) {
                            bodyEnd = layout.getLineEnd(layout.lineCount - 1, visibleEnd = true)
                        }
                    },
                    maxLines = if (root) 3 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
            }
            val remaining = links.outsidePreview(title, body, bodyEnd)
            if (remaining.isNotEmpty()) PagePills(remaining, go, Modifier.padding(start = inset))
            if (root && entry.expandable && !folded) Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
internal fun JournalSourcesAction(sourceCount: Int, openSources: () -> Unit) {
    TextButton(openSources, Modifier.semantics {
        stateDescription = appText(R.string.j_transcript_count, sourceCount)
    }, contentPadding = PaddingValues(horizontal = 8.dp)) {
        Icon(painterResource(R.drawable.ic_text_quote), null, Modifier.size(17.dp))
        Spacer(Modifier.width(6.dp))
        Text(appText(R.string.j_raw), Modifier.weight(1f, fill = false),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.width(5.dp))
        Text(sourceCount.toString(), style = MaterialTheme.typography.labelMedium)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun JournalDetail(
    block: JournalBlock, parentTitle: String?, links: List<JournalPage>, go: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val inset = if (block.kind == "todo") 48.dp else 0.dp
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        EntryTitle(block, linkedText(block.title, links, go), MaterialTheme.typography.headlineSmall, root = true)
        FlowRow(Modifier.fillMaxWidth().padding(start = inset).heightIn(min = 48.dp).wrapContentHeight(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            JournalMeta(formatDayTime(block.at, dot = true) + block.costLabel(), Modifier.align(Alignment.CenterVertically))
            if (block.parent != null && parentTitle != null) {
                Row(Modifier.align(Alignment.CenterVertically)
                    .rowClick(label = appText(R.string.j_parent)) { go("block/" + block.parent) }
                    .heightIn(min = 48.dp).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(painterResource(R.drawable.ic_corner_down_right), null, Modifier.size(15.dp).rotate(180f),
                        tint = colors.primary)
                    Text(parentTitle, color = colors.primary, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (block.value.isNotEmpty() && block.kind != "ledger") {
            Text((block.value + " " + block.unit).trim(), Modifier.padding(start = inset, top = 8.dp),
                style = MaterialTheme.typography.titleMedium, color = colors.primary)
        }
        if (block.body.isNotBlank()) {
            Text(linkedText(block.body, links, go),
                Modifier.fillMaxWidth().padding(start = inset, top = 2.dp),
                style = MaterialTheme.typography.bodyMedium, lineHeight = 25.sp, color = colors.onSurface)
        }
    }
}

@Composable
internal fun JournalTopicsHeading(count: Int, folded: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(androidx.compose.ui.res.pluralStringResource(R.plurals.j_topics, count, count),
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
internal fun JournalReference(title: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().rowClick(onClick = onClick).heightIn(min = 48.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(searchHighlight(title), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
