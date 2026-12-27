package com.locusable.admh.ui.memory

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.ChatPlan
import com.locusable.admh.data.memory.JournalMessage
import com.locusable.admh.ui.assistant.ConversationMessageText
import com.locusable.admh.ui.assistant.PreparedMarkdown
import com.locusable.admh.ui.components.AppDropdownArrow
import com.locusable.admh.ui.components.AppShapes
import com.locusable.admh.ui.components.AppSupportingText
import com.locusable.admh.ui.components.rowClick
import com.locusable.admh.ui.theme.panel

@Composable
internal fun ChatTaskList(
    plan: ChatPlan, rows: List<JournalMessage>, answers: Map<Long, PreparedMarkdown>,
    live: LiveReply?, running: Boolean, interrupted: Boolean,
    summarizing: Boolean = false, summaryError: Boolean = false,
) {
    val partial = plan.finished && !plan.successful
    var expanded by rememberSaveable(plan.successful, partial, interrupted) { mutableStateOf(!plan.successful) }
    var activity by rememberSaveable(plan.finished) { mutableStateOf(false) }
    val latest = rows.firstOrNull()
    Column(Modifier.fillMaxWidth()) {
        PlanActivity(rows, answers, live?.steps.orEmpty(), activity, running) { activity = !activity }
        Surface(Modifier.fillMaxWidth(), shape = AppShapes.floating,
            color = MaterialTheme.colorScheme.panel, contentColor = MaterialTheme.colorScheme.onSurface) {
            Column(Modifier.animateContentSize(tween(180))) {
                TaskHeader(plan, expanded, running) { expanded = !expanded }
                if (expanded) {
                    Column(Modifier.padding(horizontal = 14.dp).padding(bottom = 8.dp)) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .75f))
                        Spacer(Modifier.height(4.dp))
                        plan.tasks.forEachIndexed { i, title ->
                            val current = i == plan.results.size
                            TaskRow(title, plan.results.getOrNull(i), current && running, current && interrupted)
                        }
                    }
                }
            }
        }
        val text = if (plan.review) latest?.text else plan.aiSummary
        if (text != null && latest != null) {
            Spacer(Modifier.height(10.dp))
            ConversationMessageText(text, fromUser = false, highlightVocabulary = true,
                prepared = if (plan.review) answers[latest.id] else null)
            JournalListMeta(formatClock(latest.at), Modifier.padding(top = 4.dp))
        } else if (plan.finished && (summarizing || summaryError)) {
            AppSupportingText(appText(if (summarizing) R.string.j_plan_summarizing else R.string.j_plan_summary_failed),
                Modifier.padding(top = 10.dp))
        }
    }
}

@Composable
private fun Modifier.disclosure(expanded: Boolean, toggle: () -> Unit): Modifier =
    semantics { stateDescription = appText(if (expanded) R.string.j_expanded else R.string.j_collapsed) }
        .rowClick(role = Role.Button, label = appText(if (expanded) R.string.j_hide else R.string.j_expand), onClick = toggle)

@Composable
internal fun ActivityHeader(count: Int, expanded: Boolean, hasDetails: Boolean, running: Boolean,
    interrupted: Boolean = false, toggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tint = if (expanded || running) colors.primary else colors.onSurfaceVariant
    val control = if (hasDetails) Modifier.disclosure(expanded, toggle) else Modifier
    Row(Modifier.padding(vertical = 6.dp).background(colors.surfaceContainer, AppShapes.control)
        .then(control).heightIn(min = 36.dp).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (running) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        else Icon(painterResource(if (interrupted) R.drawable.ic_stop else R.drawable.ic_ai), null,
            Modifier.size(16.dp), tint = tint)
        Text(appText(if (!hasDetails && running) R.string.j_working else R.string.j_process),
            Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelMedium,
            color = tint, fontWeight = FontWeight.Medium)
        if (count > 0) Text(count.toString(), Modifier.background(colors.panel, CircleShape)
            .padding(horizontal = 6.dp, vertical = 1.dp),
            style = MaterialTheme.typography.labelSmall, color = tint)
        if (hasDetails) AppDropdownArrow(expanded, size = 16.dp, tint = tint)
    }
}

@Composable
private fun PlanActivity(rows: List<JournalMessage>, answers: Map<Long, PreparedMarkdown>, steps: List<String>,
    expanded: Boolean, running: Boolean, toggle: () -> Unit) {
    val count = rows.sumOf { it.steps.size } + steps.size
    val hasDetails = count > 0 || rows.any { it.plan?.review != true }
    Column(Modifier.fillMaxWidth().animateContentSize(tween(180))) {
        ActivityHeader(count, expanded, hasDetails, running, toggle = toggle)
        if (expanded && hasDetails) {
            for (row in rows.asReversed()) {
                if (row.steps.isNotEmpty()) ExecutionSteps(row.steps)
                if (row.plan?.review != true) {
                    ConversationMessageText(row.text, fromUser = false, prepared = answers[row.id],
                        modifier = Modifier.padding(start = 32.dp, bottom = 12.dp), highlightVocabulary = true)
                }
            }
            if (steps.isNotEmpty()) ExecutionSteps(steps)
        }
    }
}

@Composable
private fun TaskHeader(plan: ChatPlan, expanded: Boolean, running: Boolean, toggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).disclosure(expanded, toggle)
        .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (running && !expanded) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        } else {
            Icon(painterResource(if (plan.successful) R.drawable.ic_granted else R.drawable.ic_list_checks),
                null, Modifier.size(18.dp), tint = colors.primary)
        }
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            val title = when {
                plan.successful -> appText(R.string.j_plan_complete, plan.done)
                plan.finished -> appText(R.string.j_plan_done, plan.done)
                else -> appText(R.string.j_plan_progress)
            }
            Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                color = colors.onSurface)
            if (!plan.finished && plan.failed > 0) Text(appText(R.string.j_plan_failed, plan.failed),
                style = MaterialTheme.typography.labelMedium, color = colors.error)
            if (plan.skipped > 0) AppSupportingText(appText(R.string.j_plan_skipped, plan.skipped))
        }
        when {
            !plan.finished -> TaskCount("${plan.done}/${plan.tasks.size}", colors.primary, colors.primaryContainer)
            plan.failed > 0 -> TaskCount(appText(R.string.j_plan_failed, plan.failed),
                colors.error, colors.error.copy(alpha = .1f))
        }
        AppDropdownArrow(expanded, size = 18.dp, tint = colors.onSurfaceVariant)
    }
}

@Composable
private fun TaskCount(text: String, tint: Color, background: Color) {
    Text(text, Modifier.background(background, CircleShape).padding(horizontal = 9.dp, vertical = 2.dp),
        color = tint, style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
        fontWeight = FontWeight.SemiBold)
}

@Composable
private fun TaskRow(title: String, result: ChatPlan.Result?, running: Boolean, interrupted: Boolean) {
    val colors = MaterialTheme.colorScheme
    val done = result == ChatPlan.Result.DONE
    val failed = result == ChatPlan.Result.FAILED || interrupted
    val skipped = result == ChatPlan.Result.SKIPPED
    val status = when {
        done -> R.string.j_step_done
        failed -> R.string.j_step_failed
        skipped -> R.string.j_step_skipped
        running -> R.string.j_step_running
        else -> R.string.j_step_pending
    }
    val style = MaterialTheme.typography.labelLarge
    val inset = with(LocalDensity.current) { (style.lineHeight.toDp() - 18.dp).coerceAtLeast(0.dp) / 2 }
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp)
        .semantics(mergeDescendants = true) { stateDescription = appText(status) },
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.padding(top = inset).size(18.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            when {
                done -> Icon(painterResource(R.drawable.ic_check), null, Modifier.fillMaxSize()
                    .background(colors.onSurfaceVariant.copy(alpha = .13f), CircleShape).padding(2.dp),
                    tint = colors.onSurfaceVariant)
                failed -> Canvas(Modifier.fillMaxSize()) {
                    drawCircle(colors.error)
                    drawLine(colors.onError, Offset(center.x, size.height * .25f), Offset(center.x, size.height * .53f),
                        strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                    drawCircle(colors.onError, 1.dp.toPx(), Offset(center.x, size.height * .74f))
                }
                skipped -> Box(Modifier.width(10.dp).height(2.dp).background(colors.outline, CircleShape))
                running -> CircularProgressIndicator(Modifier.fillMaxSize(), strokeWidth = 2.dp,
                    trackColor = colors.primary.copy(alpha = .18f))
                else -> Box(Modifier.size(16.dp).border(1.5.dp, colors.outline.copy(alpha = .75f), CircleShape))
            }
        }
        Text(title, style = style, fontWeight = if (running) FontWeight.Medium else FontWeight.Normal,
            color = when {
                failed -> colors.error
                running -> colors.primary
                done || skipped -> colors.onSurfaceVariant.copy(alpha = .88f)
                else -> colors.onSurfaceVariant
            }, textDecoration = if (done) TextDecoration.LineThrough else null)
    }
}
