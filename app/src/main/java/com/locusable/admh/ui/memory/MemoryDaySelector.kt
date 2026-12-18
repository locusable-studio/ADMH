package com.locusable.admh.ui.memory

import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.os.MessageQueue
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ComposeViewContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.locusable.admh.AppLanguage
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.CalendarMarker
import com.locusable.admh.ui.common.AppIcon
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MemoryDaySelector(
    day: LocalDate, today: LocalDate, markerVersion: Any,
    loadMarkers: suspend (LocalDate, LocalDate) -> Map<LocalDate, CalendarMarker>,
    trailing: (@Composable () -> Unit)? = null,
    onSelect: (LocalDate) -> Unit,
) {
    val focus = LocalFocusManager.current
    var expanded by remember(day) { mutableStateOf(false) }
    var month by remember(day) { mutableStateOf(YearMonth.from(day)) }
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, tween(160), label = "calendar")
    val colors = MaterialTheme.colorScheme
    val locale = remember(LocalConfiguration.current) { AppLanguage.locale() }
    val fullDate = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale) }
    val weeks = remember(month, locale) { calendarWeeks(month, locale) }
    val weekdays = remember(locale) { weekdayLabels(locale) }
    val first = weeks.first().first()
    val loader by rememberUpdatedState(loadMarkers)
    val markers = remember(first, markerVersion) { mutableStateOf<Map<LocalDate, CalendarMarker>?>(null) }
    LaunchedEffect(expanded, markers) {
        if (expanded && markers.value == null) {
            markers.value = try {
                loader(first, weeks.last().last().plusDays(1))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }
    val contentLabel = remember(locale) { appText(R.string.j_has_content) }
    val summaryLabel = remember(locale) { appText(R.string.memory_daily_summary) }
    val dateLabel = remember(locale) { appText(R.string.j_date) }
    val selectedLabel = remember(day, today, locale) { formatSelectedDay(day, today, locale) }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        val menuWidth = minOf(maxWidth, 360.dp)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            Surface(
                onClick = {
                    focus.clearFocus()
                    month = YearMonth.from(day)
                    expanded = true
                },
                modifier = Modifier.semantics {
                    role = Role.Button
                    contentDescription = dateLabel
                    stateDescription = day.format(fullDate)
                },
                shape = CircleShape,
                color = if (expanded) colors.primaryContainer else colors.surfaceContainerLow,
                contentColor = if (expanded) colors.onPrimaryContainer else colors.onSurface,
            ) {
                Row(Modifier.padding(horizontal = 13.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(selectedLabel, Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.titleMedium)
                    Icon(painterResource(R.drawable.ic_expand), null, Modifier.size(16.dp).graphicsLayer { rotationZ = rotation })
                }
            }
            trailing?.invoke()
        }
        val cell = ((menuWidth - 24.dp) / 7).coerceAtLeast(1.dp)
        val density = LocalDensity.current
        val diameter = with(density) { minOf(cell, maxOf(36.dp, 24.sp.toDp() + 6.dp)) }
        val numbers = remember(density, diameter) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.CENTER
                textSize = with(density) { minOf(16.sp.toPx(), diameter.toPx() * .62f) }
                fontFeatureSettings = "tnum"
            }
        }
        val weekday = MaterialTheme.typography.labelSmall
        val weekdaySize = remember(density, cell, weekdays, weekday) {
            with(density) {
                val paint = Paint().apply { textSize = weekday.fontSize.toPx() }
                val widest = weekdays.values.maxOf { paint.measureText(it) }
                weekday.fontSize * ((cell.toPx() - 2) / widest).coerceIn(.1f, 1f)
            }
        }
        CalendarPopup(expanded, menuWidth, { expanded = false }) {
            Column(Modifier.fillMaxWidth().testTag("journal_month").semantics { popup() }
                .verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(formatCalendarMonth(month, locale), Modifier.weight(1f).padding(start = 8.dp)
                        .semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    IconButton({ month = month.minusMonths(1) }) {
                        Icon(painterResource(R.drawable.ic_chevron), appText(R.string.j_prev), Modifier.rotate(180f))
                    }
                    IconButton({ month = month.plusMonths(1) }, enabled = month < YearMonth.from(today)) {
                        AppIcon(R.drawable.ic_chevron, appText(R.string.j_next))
                    }
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    for (date in weeks.first()) {
                        Text(weekdays.getValue(date.dayOfWeek), Modifier.weight(1f), textAlign = TextAlign.Center,
                            style = weekday, fontSize = weekdaySize, maxLines = 1, color = colors.onSurfaceVariant)
                    }
                }
                for (week in weeks) {
                    Row(Modifier.fillMaxWidth()) {
                        for (date in week) {
                            CalendarDay(date, fullDate, day, today, month, markers, contentLabel, summaryLabel, diameter, numbers) {
                                expanded = false
                                if (date != day) onSelect(date)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BoxScope.CalendarPopup(
    expanded: Boolean, width: Dp, onDismiss: () -> Unit, content: @Composable () -> Unit,
) {
    val host = LocalView.current
    val parent = rememberCompositionContext()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val density = LocalDensity.current
    val background = MaterialTheme.colorScheme.surfaceContainerLow
    val currentContent by rememberUpdatedState(content)
    val dismiss by rememberUpdatedState(onDismiss)
    val anchor = remember(host) {
        View(host.context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
    }
    AndroidView(factory = { anchor }, modifier = Modifier.align(Alignment.BottomStart).size(0.dp))
    val panel = remember(host, parent, lifecycle) {
        ComposeView(host.context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(lifecycle))
            setContent { currentContent() }
            clipToOutline = true
        }
    }
    val window = remember(panel) {
        PopupWindow(panel, 0, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            setOnDismissListener { dismiss() }
        }
    }
    val widthPx = with(density) { width.roundToPx() }
    val context = remember(host, parent) { ComposeViewContext(host, parent) }
    LaunchedEffect(window, background, density) {
        window.elevation = with(density) { 8.dp.toPx() }
        panel.background = GradientDrawable().apply {
            setColor(background.toArgb())
            cornerRadius = with(density) { 24.dp.toPx() }
        }
    }
    DisposableEffect(window) {
        val queue = Looper.myQueue()
        val prepare = MessageQueue.IdleHandler {
            if (host.isAttachedToWindow && !window.isShowing) {
                panel.createComposition(context)
                panel.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(host.height, View.MeasureSpec.AT_MOST))
            }
            false
        }
        queue.addIdleHandler(prepare)
        onDispose {
            queue.removeIdleHandler(prepare)
            window.setOnDismissListener(null)
            window.dismiss()
            panel.setViewCompositionStrategy(ViewCompositionStrategy.Default)
            panel.disposeComposition()
        }
    }
    LaunchedEffect(window, expanded, widthPx) {
        when {
            !expanded -> window.dismiss()
            window.isShowing -> window.update(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
            anchor.isAttachedToWindow -> {
                if (!panel.hasComposition) panel.createComposition(context)
                window.width = widthPx
                window.showAsDropDown(anchor)
            }
            else -> dismiss()
        }
    }
}

@Composable
private fun RowScope.CalendarDay(
    date: LocalDate, fullDate: DateTimeFormatter, day: LocalDate, today: LocalDate,
    month: YearMonth, markers: State<Map<LocalDate, CalendarMarker>?>, contentLabel: String, summaryLabel: String,
    diameter: Dp, numbers: Paint, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val selected = date == day
    val enabled = date <= today
    val number = date.dayOfMonth.toString()
    val color = when {
        selected -> colors.onPrimary
        !enabled -> colors.onSurface.copy(alpha = .32f)
        date == today -> colors.primary
        date.month != month.month -> colors.onSurfaceVariant.copy(alpha = .7f)
        else -> colors.onSurface
    }
    Spacer(
        Modifier.weight(1f).height(maxOf(48.dp, diameter + 9.dp))
            .selectable(selected = selected, enabled = enabled, role = Role.Button,
                interactionSource = null, indication = ripple(bounded = false, radius = diameter / 2), onClick = onClick)
            .semantics {
                contentDescription = date.format(fullDate)
                markers.value?.get(date)?.let {
                    stateDescription = if (it == CalendarMarker.SUMMARY) summaryLabel else contentLabel
                }
            }
            .drawBehind {
                val radius = diameter.toPx() / 2
                val origin = Offset(center.x, center.y - 4.5.dp.toPx())
                if (selected) drawCircle(colors.primary, radius, origin)
                else if (date == today) drawCircle(colors.primary, radius - .5.dp.toPx(), origin, style = Stroke(1.dp.toPx()))
                numbers.color = color.toArgb()
                val baseline = origin.y - (numbers.ascent() + numbers.descent()) / 2
                drawContext.canvas.nativeCanvas.drawText(number, origin.x, baseline, numbers)
                markers.value?.get(date)?.let {
                    val dot = if (it == CalendarMarker.SUMMARY) colors.tertiary else colors.primary
                    drawCircle(dot, 2.dp.toPx(), Offset(center.x, center.y + radius))
                }
            }
    )
}
