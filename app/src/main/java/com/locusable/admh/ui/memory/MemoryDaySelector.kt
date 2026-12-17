package com.locusable.admh.ui.memory

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locusable.admh.AppLanguage
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.CalendarMarker
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.components.rowClick
import com.locusable.admh.ui.components.rowFeedback
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.WeekFields
import kotlinx.coroutines.CancellationException

@Composable
internal fun MemoryDaySelector(
    day: LocalDate, today: LocalDate, markerVersion: Any,
    loadMarkers: suspend (YearMonth) -> Map<LocalDate, CalendarMarker>,
    onSelect: (LocalDate) -> Unit,
) {
    val locale = AppLanguage.locale()
    val focus = LocalFocusManager.current
    val selectedMonth = YearMonth.from(day)
    var expanded by remember(day) { mutableStateOf(false) }
    var month by remember(day) { mutableStateOf(selectedMonth) }
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, tween(200), label = "calendar")
    val weekdays = remember(locale) { weekdayLabels(locale) }
    val firstDayOfWeek = remember(locale) {
        if (locale.language == "zh") DayOfWeek.MONDAY else WeekFields.of(locale).firstDayOfWeek
    }
    BackHandler(expanded) { expanded = false }
    val select: (LocalDate) -> Unit = { date ->
        focus.clearFocus()
        expanded = false
        if (date != day && date <= today) onSelect(date)
    }

    val first = month.atDay(1)
    val offset = (first.dayOfWeek.value - firstDayOfWeek.value + 7) % 7
    val gridStart = first.minusDays(offset.toLong())
    val weeks = (offset + month.lengthOfMonth() + 6) / 7
    val pivot = if (month == selectedMonth) (offset + day.dayOfMonth - 1) / 7 else 0
    val selectedWeekStart = day.minusDays(((day.dayOfWeek.value - firstDayOfWeek.value + 7) % 7).toLong())
    val rangeStart = if (expanded) gridStart else selectedWeekStart
    val rangeEnd = if (expanded) gridStart.plusWeeks(weeks.toLong()).minusDays(1) else selectedWeekStart.plusDays(6)
    val markerMonths = buildList {
        var cursor = YearMonth.from(rangeStart)
        val last = YearMonth.from(rangeEnd)
        while (!cursor.isAfter(last)) {
            add(cursor)
            cursor = cursor.plusMonths(1)
        }
    }
    val markers by key(markerMonths) {
        produceState(emptyMap<LocalDate, CalendarMarker>(), markerVersion) {
            value = try {
                markerMonths.fold(emptyMap<LocalDate, CalendarMarker>()) { all, value ->
                    all + loadMarkers(value)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyMap()
            }
        }
    }

    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                Row(Modifier.rowClick(role = Role.Button) {
                    focus.clearFocus()
                    if (!expanded) month = selectedMonth
                    expanded = !expanded
                }.semantics {
                    contentDescription = appText(R.string.j_date)
                    stateDescription = appText(if (expanded) R.string.j_expanded else R.string.j_collapsed)
                }.heightIn(min = 48.dp).padding(6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(formatDateHeading(if (expanded) month.atDay(1) else day, expanded),
                        Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleLarge)
                    Icon(painterResource(R.drawable.ic_expand), null, Modifier.size(18.dp).rotate(rotation),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (expanded) {
                Row {
                    IconButton({ month = month.minusMonths(1) }) {
                        Icon(painterResource(R.drawable.ic_chevron), appText(R.string.j_prev), Modifier.rotate(180f))
                    }
                    IconButton({ month = month.plusMonths(1) }, enabled = month < YearMonth.from(today)) {
                        AppIcon(R.drawable.ic_chevron, appText(R.string.j_next))
                    }
                }
            }
        }
        val gridScroll = key(month, expanded) { rememberScrollState() }
        Column(Modifier.fillMaxWidth().verticalScroll(gridScroll).testTag(if (expanded) "journal_month" else "journal_week")
            .padding(top = 9.dp, bottom = 15.dp)) {
            AnimatedVisibility(expanded, enter = expandVertically(tween(180)), exit = shrinkVertically(tween(180))) {
                Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    repeat(7) { index ->
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            Text(weekdays.getValue(gridStart.plusDays(index.toLong()).dayOfWeek),
                                fontSize = 12.sp, lineHeight = 19.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            AnimatedVisibility(expanded && pivot > 0, enter = expandVertically(tween(220), Alignment.Bottom),
                exit = shrinkVertically(tween(200), Alignment.Bottom)) {
                Column {
                    repeat(pivot) { week ->
                        CalendarWeek(gridStart.plusWeeks(week.toLong()), day, today, month, markers, weekdays,
                            showWeekdays = false, select = select)
                    }
                }
            }
            CalendarWeek(if (expanded) gridStart.plusWeeks(pivot.toLong()) else selectedWeekStart,
                day, today, month.takeIf { expanded }, markers, weekdays,
                showWeekdays = !expanded, select = select)
            AnimatedVisibility(expanded && pivot + 1 < weeks, enter = expandVertically(tween(220), Alignment.Top),
                exit = shrinkVertically(tween(200), Alignment.Top)) {
                Column {
                    for (week in pivot + 1 until weeks) {
                        CalendarWeek(gridStart.plusWeeks(week.toLong()), day, today, month, markers, weekdays,
                            showWeekdays = false, select = select)
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarWeek(
    weekStart: LocalDate, day: LocalDate, today: LocalDate, month: YearMonth?,
    markers: Map<LocalDate, CalendarMarker>, weekdays: Map<DayOfWeek, String>,
    showWeekdays: Boolean, select: (LocalDate) -> Unit,
) {
    val locale = AppLanguage.locale()
    val palette = MaterialTheme.colorScheme
    val diameter = with(LocalDensity.current) { maxOf(32.dp, 24.sp.toDp() + 6.dp) }
    val format = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        repeat(7) { index ->
            val date = weekStart.plusDays(index.toLong())
            val active = day == date
            val marker = markers[date]
            val muted = date > today || (month != null && YearMonth.from(date) != month)
            val mutedColor = palette.onSurface.copy(alpha = 0.38f)
            val interaction = remember(date) { MutableInteractionSource() }
            Column(
                Modifier.weight(1f).heightIn(min = 60.dp)
                    .selectable(selected = active, enabled = date <= today, role = Role.Button,
                        interactionSource = interaction, indication = null) { select(date) }
                    .semantics {
                        contentDescription = date.format(format)
                        if (marker != null) stateDescription = appText(
                            if (marker == CalendarMarker.SUMMARY) R.string.memory_daily_summary else R.string.j_has_content)
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                AnimatedVisibility(showWeekdays, enter = expandVertically(tween(180)), exit = shrinkVertically(tween(180))) {
                    Text(weekdays.getValue(date.dayOfWeek), Modifier.padding(bottom = 2.dp),
                        fontSize = 12.sp, lineHeight = 19.sp,
                        color = if (muted) mutedColor else palette.onSurfaceVariant)
                }
                Box(Modifier.width(diameter).aspectRatio(1f)
                    .background(if (active) palette.primary else Color.Transparent, CircleShape)
                    .rowFeedback(interaction, CircleShape), contentAlignment = Alignment.Center) {
                    Text(date.dayOfMonth.toString(), fontSize = 16.sp, lineHeight = 20.sp, maxLines = 1,
                        color = when {
                            active -> palette.onPrimary
                            muted -> mutedColor
                            date == today -> palette.primary
                            else -> palette.onSurface
                        })
                }
                Box(Modifier.height(9.dp), contentAlignment = Alignment.Center) {
                    if (marker != null) {
                        val color = if (marker == CalendarMarker.SUMMARY) palette.tertiary else palette.primary
                        Box(Modifier.size(4.dp).background(color, CircleShape))
                    }
                }
            }
        }
    }
}
