package com.locusable.admh.ui.memory

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locusable.admh.AppLanguage
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.CalendarMarker
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.components.rowFeedback
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException

private const val monthRows = 6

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
    var month by remember { mutableStateOf(YearMonth.from(day)) }
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, tween(160), label = "calendar")
    val colors = MaterialTheme.colorScheme
    val locale = AppLanguage.locale()
    val fullDate = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale) }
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
                    contentDescription = appText(R.string.j_date)
                    stateDescription = day.format(fullDate)
                },
                shape = CircleShape,
                color = if (expanded) colors.primaryContainer else colors.surfaceContainerLow,
                contentColor = if (expanded) colors.onPrimaryContainer else colors.onSurface,
            ) {
                Row(Modifier.padding(horizontal = 13.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(formatSelectedDay(day, today, locale), Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.titleMedium)
                    Icon(painterResource(R.drawable.ic_expand), null, Modifier.size(16.dp).rotate(rotation))
                }
            }
            trailing?.invoke()
        }
        DropdownMenu(
            expanded = expanded, onDismissRequest = { expanded = false },
            modifier = Modifier.width(menuWidth).testTag("journal_month"),
            shape = RoundedCornerShape(24.dp), containerColor = colors.surfaceContainerLow,
            shadowElevation = 8.dp,
        ) {
            val start = remember(month, locale) { calendarGridStart(month, locale) }
            val markers by key(start) {
                produceState(emptyMap<LocalDate, CalendarMarker>(), markerVersion) {
                    value = try {
                        loadMarkers(start, start.plusWeeks(monthRows.toLong()))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        emptyMap()
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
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
                val cell = ((menuWidth - 24.dp) / 7).coerceAtLeast(1.dp)
                val weekdays = remember(locale) { weekdayLabels(locale) }
                val weekday = MaterialTheme.typography.labelSmall
                val measurer = rememberTextMeasurer()
                val widest = remember(weekdays, weekday, measurer) {
                    weekdays.values.maxOf { measurer.measure(it, weekday, softWrap = false).size.width }
                }
                val density = LocalDensity.current
                val weekdaySize = with(density) { weekday.fontSize * ((cell.toPx() - 2) / widest).coerceIn(.1f, 1f) }
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    repeat(7) { index ->
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            Text(weekdays.getValue(start.plusDays(index.toLong()).dayOfWeek),
                                style = weekday, fontSize = weekdaySize, maxLines = 1, color = colors.onSurfaceVariant)
                        }
                    }
                }
                val diameter = with(density) { minOf(cell, maxOf(36.dp, 24.sp.toDp() + 6.dp)) }
                val dateStyle = with(density) {
                    MaterialTheme.typography.bodyMedium.copy(
                        fontSize = minOf(16.sp.toDp(), diameter * .62f).toSp(),
                        lineHeight = minOf(20.sp.toDp(), diameter * .85f).toSp(),
                        fontFeatureSettings = "tnum",
                    )
                }
                repeat(monthRows) { week ->
                    Row(Modifier.fillMaxWidth()) {
                        repeat(7) { index ->
                            val date = start.plusDays(week * 7L + index)
                            CalendarDay(date, fullDate, day, today, month, markers[date], diameter, dateStyle) {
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
    month: YearMonth, marker: CalendarMarker?, diameter: Dp, style: TextStyle, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val selected = date == day
    val enabled = date <= today
    val interaction = remember(date) { MutableInteractionSource() }
    Column(
        Modifier.weight(1f).heightIn(min = 48.dp)
            .selectable(selected = selected, enabled = enabled, role = Role.Button,
                interactionSource = interaction, indication = null, onClick = onClick)
            .semantics {
                contentDescription = date.format(fullDate)
                if (marker != null) stateDescription = appText(
                    if (marker == CalendarMarker.SUMMARY) R.string.memory_daily_summary else R.string.j_has_content)
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        val todayOutline = if (date == today && !selected) Modifier.border(1.dp, colors.primary, CircleShape) else Modifier
        Box(Modifier.size(diameter).then(todayOutline)
            .background(if (selected) colors.primary else Color.Transparent, CircleShape)
            .rowFeedback(interaction, CircleShape), contentAlignment = Alignment.Center) {
            Text(date.dayOfMonth.toString(), style = style, maxLines = 1,
                color = when {
                    selected -> colors.onPrimary
                    !enabled -> colors.onSurface.copy(alpha = .32f)
                    date == today -> colors.primary
                    YearMonth.from(date) != month -> colors.onSurfaceVariant.copy(alpha = .7f)
                    else -> colors.onSurface
                })
        }
        Box(Modifier.height(9.dp), contentAlignment = Alignment.Center) {
            if (marker != null) {
                val color = if (marker == CalendarMarker.SUMMARY) colors.tertiary else colors.primary
                Box(Modifier.size(4.dp).background(color, CircleShape))
            }
        }
    }
}
