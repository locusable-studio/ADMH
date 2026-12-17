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

@Composable
private fun linkedText(text: String, links: List<JournalPage>, go: (String) -> Unit): AnnotatedString {
    val color = MaterialTheme.colorScheme.primary
    val clean = text.displayJournalText()
    val styled = com.locusable.admh.ui.components.searchHighlight(clean)
    if (links.isEmpty()) return styled
    val pattern = remember(links) { Regex(links.sortedByDescending { it.name.length }.joinToString("|") {
        Regex.escape(it.name)
    },RegexOption.IGNORE_CASE) }
    return buildAnnotatedString {
        append(styled)
        for (hit in pattern.findAll(clean)) {
            val page = links.first { it.name.equals(hit.value,true) }
            addLink(LinkAnnotation.Clickable(page.id,TextLinkStyles(SpanStyle(color=color,fontWeight=FontWeight.SemiBold,textDecoration=TextDecoration.Underline))) { go("page/"+page.id) },
                hit.range.first,hit.range.last+1)
        }
    }
}

@Composable
private fun Modifier.topicBranch(entry: JournalItem, collapsed: Boolean): Modifier {
    val color = MaterialTheme.colorScheme.primary
    val line = color.copy(alpha = .22f)
    val dot = color.copy(alpha = .76f)
    val maxDepth = if (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp <= 370 ||
        androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.2f) 3 else 6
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun JournalRow(
    entry: JournalItem, pages: List<JournalPage>, go: (String) -> Unit,
    collapsed: Boolean, onToggle: () -> Unit, detail: Boolean = false,
) {
    val block = entry.block
    val root = entry.depth == 0
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val links = if (detail) pages.filter { it.id in block.pages } else emptyList()
    val title = linkedText(block.title, links, go)
    var failed by remember(block.id) { mutableStateOf(false) }
    val palette = MaterialTheme.colorScheme
    val task = block.kind == "todo"
    val folded = entry.expandable && collapsed
    val open = { go("block/" + block.id) }
    val openDetail = if (detail) Modifier else Modifier.rowClick(onClick = open)
    val titleStyle = MaterialTheme.typography.titleMedium.copy(
        fontSize = if (root) 17.sp else 15.sp,
        lineHeight = if (root) 25.sp else 24.sp,
        fontWeight = if (root) FontWeight.SemiBold else FontWeight.Medium,
    )
    val spacing = if (root) Modifier.padding(top = if (detail) 8.dp else 26.dp)
        else Modifier.topicBranch(entry, folded).animateContentSize(tween(180))
    Column(Modifier.fillMaxWidth().then(spacing).then(openDetail)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = if (root) Alignment.CenterVertically else Alignment.Top) {
            Column(Modifier.weight(1f)) {
                if (root) {
                    val cost = if (block.kind == "ledger") {
                        val amount = block.value.toBigDecimalOrNull()
                        val sign = if (amount?.signum() == -1) R.string.j_spent else R.string.j_received
                        "    " + appText(sign) + (if (block.unit == "CNY") "¥" else block.unit + " ") +
                            (amount?.abs()?.toPlainString() ?: block.value)
                    } else ""
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        Text((if (detail) formatDayTime(block.at, dot = true) else formatClock(block.at)) + cost,
                            style = MaterialTheme.typography.bodySmall, fontSize = 13.sp, lineHeight = 20.sp,
                            color = palette.onSurfaceVariant)
                        if (entry.children > 0) {
                            val count = androidx.compose.ui.res.pluralStringResource(R.plurals.j_topics, entry.children, entry.children)
                            Text("·  " + count, color = palette.primary, style = MaterialTheme.typography.labelMedium,
                                fontSize = 13.sp, lineHeight = 20.sp)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().heightIn(min = if (root) 36.dp else 48.dp),
                    verticalAlignment = if (root) Alignment.CenterVertically else Alignment.Top) {
                    if (task) Checkbox(
                        checked = block.done,
                        onCheckedChange = {
                            scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
                                try { JournalStore.complete(context, block) }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { failed = true }
                            }
                        },
                        modifier = Modifier.size(48.dp).semantics {
                            contentDescription = appText(if (block.done) R.string.j_completed else R.string.j_todo)
                        },
                    )
                    Text(title, style = titleStyle,
                        modifier = Modifier.weight(1f).padding(vertical = if (root) 5.dp else 12.dp)
                            .then(if (root) Modifier.semantics { heading() } else Modifier),
                        color = when {
                            task && block.done -> palette.onSurfaceVariant
                            task -> palette.primary
                            else -> palette.onSurface
                        },
                        textDecoration = if (task && block.done) TextDecoration.LineThrough else null)
                }
            }
            if (entry.expandable) {
                val angle by animateFloatAsState(if (folded) 0f else 180f, tween(180), label = "journalChevron")
                val state = appText(if (folded) R.string.j_collapsed else R.string.j_expanded)
                IconButton(onToggle, Modifier.size(48.dp).semantics { stateDescription = state }) {
                    val icon = if (root) Modifier.size(32.dp).background(palette.surfaceContainerLow, CircleShape).padding(6.dp)
                        else Modifier.size(17.dp)
                    Icon(painterResource(R.drawable.ic_expand), appText(R.string.j_open), icon.rotate(angle),
                        tint = if (root) palette.primary else palette.onSurfaceVariant)
                }
            }
        }
        if (failed) Text(appText(R.string.save_failed), color = palette.error)
        if (root || !folded) {
            val inset = if (task) 48.dp else 0.dp
            if (block.value.isNotEmpty() && (detail || !root) && block.kind != "ledger")
                Text((block.value + " " + block.unit).trim(), Modifier.padding(start = inset),
                    style = MaterialTheme.typography.bodyMedium, color = palette.primary)
            if (block.body.isNotBlank()) {
                Text(linkedText(block.body, links, go),
                    Modifier.fillMaxWidth().padding(start = inset, bottom = if (root) 0.dp else 7.dp),
                    style = MaterialTheme.typography.bodyMedium, fontSize = 14.sp, lineHeight = 23.sp,
                    color = palette.onSurfaceVariant,
                    maxLines = if (root && !detail) 3 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
            }
            if (root && entry.expandable && !folded) Spacer(Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PagePills(block: JournalBlock, pages:List<JournalPage>,go:(String)->Unit) {
    if (block.pages.isEmpty()) return
    Caption(appText(R.string.j_links))
    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        for (page in pages.filter { it.id in block.pages }) AppPill(page.name) { go("page/" + page.id) }
    }
}
