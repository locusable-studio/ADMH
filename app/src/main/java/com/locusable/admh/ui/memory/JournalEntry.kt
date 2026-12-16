package com.locusable.admh.ui.memory

import androidx.compose.ui.draw.drawBehind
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun JournalRow(block: JournalBlock, pages: List<JournalPage>, go: (String) -> Unit, detail: Boolean,
    depth: Int, toggle: (() -> Unit)?, collapsed: Boolean = false, timeline: Boolean = false, onLongClick: (() -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val links = pages.filter { it.id in block.pages }
    val primary = MaterialTheme.colorScheme.primary
    val title = linkedText(block.title,links,go)
    var failed by remember { mutableStateOf(false) }
    val palette = MaterialTheme.colorScheme
    val root = timeline && depth == 0
    val branch = Modifier.padding(start=5.dp).drawBehind {
        val x=1.dp.toPx()
        val color = if (timeline) primary.copy(alpha = 0.32f) else palette.outlineVariant
        drawLine(color,Offset(x,0f),Offset(x,size.height),2.dp.toPx())
    }.padding(start=16.dp)
    val small = MaterialTheme.typography.bodyMedium.copy(fontSize=14.sp,lineHeight=24.sp,fontWeight=FontWeight.Medium)
    val titleStyle = when {
        root -> MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
        timeline -> small.copy(fontSize = 15.sp)
        depth > 0 -> small
        else -> MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium, lineHeight = 26.sp)
    }
    val indent = (depth.coerceIn(1,6)-1).times(18).dp
    val task = block.kind=="todo"
    val open = { go("block/"+block.id) }
    val spacing = when {
        root -> Modifier.padding(top = 24.dp)
        timeline -> branch.padding(start = indent)
        else -> Modifier.padding(start = indent)
    }
    Column(Modifier.fillMaxWidth().then(spacing)
        .then(if(detail) Modifier else Modifier.rowClick(onLongClick = onLongClick, onClick = open))
        .then(when {
            root -> Modifier
            timeline -> Modifier.heightIn(min = 48.dp).padding(vertical = 4.dp)
            depth > 0 -> branch
            else -> Modifier.padding(top = 8.dp)
        }), verticalArrangement = Arrangement.Center) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (depth == 0) {
                    val cost=if(block.kind=="ledger") {
                        val amount=block.value.toBigDecimalOrNull()
                        val sign=if(amount?.signum()==-1) R.string.j_spent else R.string.j_received
                        "    "+appText(sign)+" "+(if(block.unit=="CNY") "¥" else block.unit+" ")+(amount?.abs()?.toPlainString() ?: block.value)
                    } else ""
                    Text(memoryTime(block.at,if(detail && com.locusable.admh.AppLanguage.locale().language=="zh") "M 月 d 日 · HH:mm"
                        else if(detail) "MMM d · HH:mm" else "HH:mm")+cost,
                        style=MaterialTheme.typography.bodySmall,color=palette.onSurfaceVariant)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (task) Checkbox(
                        checked = block.done,
                        onCheckedChange = {
                            scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
                                try { JournalStore.complete(context, block) }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { failed = true }
                            }
                        },
                        modifier = Modifier.semantics {
                            contentDescription = appText(if (block.done) R.string.j_completed else R.string.j_todo)
                        },
                    )
                    Text(title, style = titleStyle,
                        modifier = if (root) Modifier.semantics { heading() } else Modifier,
                        color = if (task) primary else palette.onSurface,
                        textDecoration = if (task && block.done) TextDecoration.LineThrough else null)
                }
            }
            if (toggle != null) {
                IconButton(toggle) {
                    val image = if (collapsed) R.drawable.ic_chevron else R.drawable.ic_expand
                    Icon(painterResource(image), appText(R.string.j_open),
                        Modifier.size(20.dp), tint = palette.onSurfaceVariant)
                }
            }
        }
        if (root && !collapsed) Spacer(Modifier.height(8.dp))
        if (block.value.isNotEmpty() && (detail || depth>0) && block.kind!="ledger")
            Text((block.value+" "+block.unit).trim(),style=small,color=primary)
        if (failed) Text(appText(R.string.save_failed),color=palette.error)
        if (!collapsed && block.body.isNotBlank()) {
            val bodyInset = when {
                root -> branch.padding(bottom = 4.dp)
                timeline -> Modifier.padding(top = 3.dp)
                else -> Modifier.padding(top = 10.dp).then(branch)
            }
            Text(linkedText(block.body,links,go), bodyInset,
                style = if (timeline) small.copy(fontWeight = FontWeight.Normal, lineHeight = 22.sp) else small,
                color = if (timeline) palette.onSurfaceVariant else palette.onSurface,
                maxLines=if(detail) Int.MAX_VALUE else 3,overflow=TextOverflow.Ellipsis)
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

internal fun memoryTime(at: Long, pattern: String = "MM-dd HH:mm:ss"): String =
    java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern(pattern))
