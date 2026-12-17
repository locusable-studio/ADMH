package com.locusable.admh.ui.memory

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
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
import com.locusable.admh.ui.components.AppShapes
import com.locusable.admh.ui.components.rowClick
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
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.rowClick {
                    focus.clearFocus()
                    if (!expanded) month = selectedMonth
                    expanded = !expanded
                }.semantics { contentDescription = appText(R.string.j_date) }
                    .heightIn(min = 48.dp).padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(formatDateHeading(day, expanded), style = MaterialTheme.typography.headlineMedium)
                    Icon(painterResource(R.drawable.ic_expand), null, Modifier.rotate(rotation))
                }
                if (day != today) {
                    TextButton({ select(today) }, shape = AppShapes.control,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                        Text(appText(R.string.j_today), style = MaterialTheme.typography.labelLarge)
                    }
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
            if (expanded) {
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
                            showWeekdays = !expanded, select = select)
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
                            showWeekdays = !expanded, select = select)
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
    val format = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        repeat(7) { index ->
            val date = weekStart.plusDays(index.toLong())
            val active = day == date
            val marker = markers[date]
            val muted = date > today || (month != null && YearMonth.from(date) != month)
            val label = date.format(format)
            Surface({ select(date) }, Modifier.weight(1f).semantics {
                selected = active
                contentDescription = label
                if (marker != null) stateDescription = appText(
                    if (marker == CalendarMarker.SUMMARY) R.string.memory_daily_summary else R.string.j_has_content)
            }, enabled = date <= today, shape = RoundedCornerShape(20.dp),
                color = if (active) palette.primary else palette.surface,
                contentColor = when {
                    active -> palette.onPrimary
                    muted -> palette.onSurface.copy(alpha = 0.38f)
                    date == today -> palette.primary
                    else -> palette.onSurface
                }) {
                Box(contentAlignment = Alignment.Center) {
                    Column(Modifier.fillMaxWidth().heightIn(min = if (showWeekdays) 60.dp else 44.dp)
                        .padding(vertical = if (showWeekdays) 6.dp else 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
                        if (showWeekdays) Text(weekdays.getValue(date.dayOfWeek), fontSize = 12.sp, lineHeight = 19.sp,
                            color = if (active || muted) LocalContentColor.current else palette.onSurfaceVariant)
                        Text(date.dayOfMonth.toString(), fontSize = 16.sp, lineHeight = 25.sp)
                    }
                    if (marker != null) {
                        val color = if (active) palette.onPrimary else if (marker == CalendarMarker.SUMMARY) palette.tertiary else palette.primary
                        Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 2.dp).size(4.dp).background(color, CircleShape))
                    }
                }
            }
        }
    }
}
