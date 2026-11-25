package com.locusable.admh.ui.memory

import com.locusable.admh.domain.memory.CalendarDayStatus
import androidx.compose.foundation.background
import kotlinx.coroutines.CancellationException

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.locusable.admh.AppLanguage
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.components.AppShapes
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.WeekFields

@Composable
internal fun MemoryDaySelector(
    selected: LocalDate, today: LocalDate, markerVersion: Any?,
    loadMarkers: suspend (YearMonth) -> Map<LocalDate, CalendarDayStatus>,
    onSelect: (LocalDate) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var monthText by rememberSaveable(selected.toString()) { mutableStateOf(YearMonth.from(selected).toString()) }
    var anchorWidth by remember { mutableIntStateOf(0) }
    val popupWidth = with(LocalDensity.current) { anchorWidth.toDp() }
    val calendarRowHeight = 48.dp
    val month=YearMonth.parse(monthText)
    val locale=AppLanguage.locale()
    val loader by rememberUpdatedState(loadMarkers)
    var markers by remember(month, markerVersion) { mutableStateOf<Map<LocalDate, CalendarDayStatus>>(emptyMap()) }
    LaunchedEffect(expanded, month, markerVersion) {
        if (expanded) {
            try { markers = loader(month) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { markers = emptyMap() }
        }
    }
    val summaryMarker = appText(R.string.calendar_summary_marker)
    val contentMarker = appText(R.string.calendar_content_marker)
    Box(Modifier.fillMaxWidth().onSizeChanged { anchorWidth = it.width }) {
        Surface(shape=AppShapes.container,color=MaterialTheme.colorScheme.surfaceContainerLow) {
            Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
                IconButton(onClick={onSelect(selected.minusDays(1))}) {
                    Box(Modifier.rotate(180f)) { AppIcon(R.drawable.ic_chevron,appText(R.string.memory_previous_day)) }
                }
                TextButton(onClick={ if (!expanded) monthText=YearMonth.from(selected).toString(); expanded=!expanded },modifier=Modifier.weight(1f)) {
                    Text(selected.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)))
                    Spacer(Modifier.width(4.dp))
                    Box(Modifier.rotate(if(expanded) 270f else 90f)) {
                        AppIcon(R.drawable.ic_chevron,appText(if(expanded) R.string.memory_calendar_close else R.string.memory_calendar_open))
                    }
                }
                IconButton(onClick={onSelect(selected.plusDays(1))},enabled=selected<today) {
                    AppIcon(R.drawable.ic_chevron,appText(R.string.memory_next_day))
                }
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.width(popupWidth),
            shape = AppShapes.container,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    IconButton(onClick={monthText=month.minusMonths(1).toString()}) {
                        Box(Modifier.rotate(180f)) { AppIcon(R.drawable.ic_chevron,appText(R.string.memory_previous_month)) }
                    }
                    Text(month.format(DateTimeFormatter.ofPattern("yyyy / MM",locale)),Modifier.weight(1f),
                        style=MaterialTheme.typography.titleSmall,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
                    IconButton(onClick={monthText=month.plusMonths(1).toString()},enabled=month<YearMonth.from(today)) {
                        AppIcon(R.drawable.ic_chevron,appText(R.string.memory_next_month))
                    }
                }
                val first=WeekFields.of(locale).firstDayOfWeek
                Row(Modifier.fillMaxWidth()) {
                    repeat(7) { index ->
                        Text(first.plus(index.toLong()).getDisplayName(TextStyle.NARROW,locale),Modifier.weight(1f),
                            style=MaterialTheme.typography.labelMedium,textAlign=androidx.compose.ui.text.style.TextAlign.Center,
                            color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                val offset=(month.atDay(1).dayOfWeek.value-first.value+7)%7
                repeat((offset+month.lengthOfMonth()+6)/7) { week ->
                    Row(Modifier.fillMaxWidth()) {
                        repeat(7) { weekday ->
                            val number=week*7+weekday-offset+1
                            Box(Modifier.weight(1f).height(calendarRowHeight),contentAlignment=Alignment.Center) {
                                if(number in 1..month.lengthOfMonth()) {
                                    val date=month.atDay(number)
                                    TextButton(onClick={onSelect(date); expanded=false},enabled=date<=today,
                                        modifier=Modifier.fillMaxSize().semantics {
                                            this.selected=date==selected
                                            val label = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale))
                                            contentDescription = when (markers[date]) {
                                                CalendarDayStatus.SUMMARY -> "$label · $summaryMarker"
                                                CalendarDayStatus.CONTENT -> "$label · $contentMarker"
                                                else -> label
                                            }
                                        },shape=CircleShape,contentPadding=PaddingValues(0.dp),
                                        colors=ButtonDefaults.textButtonColors(
                                            containerColor=if(date==selected) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent,
                                            contentColor=if(date==selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface)) {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                            Text(number.toString())
                                            markers[date]?.let { status ->
                                                Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp)
                                                    .size(5.dp).background(
                                                        if (status == CalendarDayStatus.SUMMARY) MaterialTheme.colorScheme.tertiary
                                                        else MaterialTheme.colorScheme.primary, CircleShape))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if(selected!=today) TextButton(onClick={onSelect(today); expanded=false},modifier=Modifier.align(Alignment.CenterHorizontally)) {
                    Text(appText(R.string.memory_today))
                }
            }
        }
    }
}
