package com.locusable.admh.ui.memory

import android.graphics.Paint
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.StrokeCap
import com.locusable.admh.AppLanguage
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.CalendarMarker
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.components.AppDropdownArrow
import com.locusable.admh.ui.components.AppDropdownPopup
import com.locusable.admh.ui.components.rowClick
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
    val colors = MaterialTheme.colorScheme
    val locale = remember(LocalConfiguration.current) { AppLanguage.locale() }
    val fullDate = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale) }
    val weeks = remember(month, locale) { calendarWeeks(month, locale) }
    val weekdays = remember(locale) { weekdayLabels(locale) }
    val first = weeks.first().first()
    val loader by rememberUpdatedState(loadMarkers)
    val markers = remember(first) { mutableStateOf<Map<LocalDate, CalendarMarker>?>(null) }
    var loadedVersion by remember(first) { mutableStateOf<Any?>(null) }
    LaunchedEffect(expanded, first, markerVersion) {
        if (!expanded && loadedVersion != markerVersion) markers.value = null
        if (expanded && loadedVersion != markerVersion) {
            try {
                markers.value = loader(first, weeks.last().last().plusDays(1))
                loadedVersion = markerVersion
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                loadedVersion = null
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
            Row(Modifier.rowClick(role = Role.Button) {
                    focus.clearFocus()
                    month = YearMonth.from(day)
                    expanded = true
                }.semantics {
                    contentDescription = dateLabel
                    stateDescription = day.format(fullDate)
                }.heightIn(min = 48.dp).padding(end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_calendar_days), null, Modifier.size(20.dp), tint = colors.primary)
                }
                Text(selectedLabel, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleLarge,
                    color = if (expanded) colors.primary else colors.onSurface)
                Text(day.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, locale), Modifier.padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                AppDropdownArrow(expanded, tint = if (expanded) colors.primary else colors.onSurfaceVariant)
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
        if (expanded) AppDropdownPopup(menuWidth, { expanded = false }) {
            Column(Modifier.fillMaxWidth().testTag("journal_month").selectableGroup()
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
                HorizontalDivider(Modifier.padding(horizontal = 6.dp), color = colors.outlineVariant.copy(alpha = .65f))
                Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp)) {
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
private fun RowScope.CalendarDay(
    date: LocalDate, fullDate: DateTimeFormatter, day: LocalDate, today: LocalDate,
    month: YearMonth, markers: State<Map<LocalDate, CalendarMarker>?>, contentLabel: String, summaryLabel: String,
    diameter: Dp, numbers: Paint, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val selected = date == day
    val enabled = date <= today
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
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
                interactionSource = source, indication = null, onClick = onClick)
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
                if (pressed && enabled) drawCircle(if (selected) colors.onPrimary.copy(alpha = .1f) else colors.primary.copy(alpha = .08f), radius, origin)
                if (focused) drawCircle(if (selected) colors.onPrimary else colors.primary,
                    radius - 1.dp.toPx(), origin, style = Stroke(1.dp.toPx()))
                numbers.color = color.toArgb()
                val baseline = origin.y - (numbers.ascent() + numbers.descent()) / 2
                drawContext.canvas.nativeCanvas.drawText(number, origin.x, baseline, numbers)
                markers.value?.get(date)?.let {
                    val at = Offset(center.x, center.y + radius)
                    if (it == CalendarMarker.SUMMARY) {
                        val half = Offset(3.dp.toPx(), 0f)
                        drawLine(colors.tertiary, at - half, at + half, 3.dp.toPx(), StrokeCap.Round)
                    } else drawCircle(colors.primary, 2.dp.toPx(), at)
                }
            }
    )
}
