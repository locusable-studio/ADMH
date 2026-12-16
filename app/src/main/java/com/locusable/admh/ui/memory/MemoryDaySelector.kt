package com.locusable.admh.ui.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.sp
import com.locusable.admh.data.memory.CalendarMarker
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.locusable.admh.ui.components.rowClick
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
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
import kotlinx.coroutines.CancellationException

@Composable
internal fun MemoryDaySelector(
    day: LocalDate, today: LocalDate, markerVersion: Any,
    loadMarkers: suspend (YearMonth) -> Map<LocalDate, CalendarMarker>,
    onSelect: (LocalDate) -> Unit,
) {
    val locale = AppLanguage.locale()
    val palette = MaterialTheme.colorScheme
    var expanded by remember(day) { mutableStateOf(false) }
    var month by remember(day) { mutableStateOf(YearMonth.from(day)) }
    var width by remember { mutableIntStateOf(0) }
    val columnSpacing = Arrangement.spacedBy(2.dp)
    val popupWidth = with(LocalDensity.current) { width.toDp() }
    fun select(date: LocalDate) {
        expanded = false
        if (date != day && date <= today) onSelect(date)
    }
    Box(Modifier.fillMaxWidth().onSizeChanged { width = it.width }) {
        Row(Modifier.rowClick {
            month = YearMonth.from(day)
            expanded = true
        }.semantics { contentDescription = appText(R.string.j_date) }.heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            val pattern = if (locale.language == "zh") "M 月 d 日" else "MMM d"
            Text(day.format(DateTimeFormatter.ofPattern(pattern, locale)), style = MaterialTheme.typography.headlineMedium)
            Icon(painterResource(R.drawable.ic_expand), null, Modifier.rotate(if (expanded) 180f else 0f))
        }
        DropdownMenu(expanded, { expanded = false }, modifier = Modifier.width(popupWidth),
            shape = AppShapes.container, containerColor = palette.surfaceContainerHigh) {
            val markers by key(month) {
                produceState(emptyMap<LocalDate, CalendarMarker>(), markerVersion) {
                    value = try { loadMarkers(month) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { emptyMap() }
                }
            }
            Column(Modifier.fillMaxWidth().testTag("journal_month")) {
                Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ month = month.minusMonths(1) }) {
                        Icon(painterResource(R.drawable.ic_chevron), appText(R.string.j_prev), Modifier.rotate(180f))
                    }
                    val pattern = if (locale.language == "zh") "yyyy年M月" else "MMMM yyyy"
                    Text(month.format(DateTimeFormatter.ofPattern(pattern, locale)), Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                    IconButton({ month = month.plusMonths(1) }, enabled = month < YearMonth.from(today)) {
                        AppIcon(R.drawable.ic_chevron, appText(R.string.j_next))
                    }
                }
                val first = java.time.DayOfWeek.MONDAY
                Row(Modifier.fillMaxWidth(), horizontalArrangement = columnSpacing) {
                    repeat(7) {
                        Text(first.plus(it.toLong()).getDisplayName(TextStyle.NARROW, locale), Modifier.weight(1f),
                            style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center,
                            color = palette.onSurfaceVariant)
                    }
                }
                val offset = (month.atDay(1).dayOfWeek.value - first.value + 7) % 7
                repeat((offset + month.lengthOfMonth() + 6) / 7) { week ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = columnSpacing) {
                        repeat(7) { column ->
                            val number = week * 7 + column - offset + 1
                            Box(Modifier.weight(1f).height(48.dp), contentAlignment = Alignment.Center) {
                                if (number in 1..month.lengthOfMonth()) {
                                    val date = month.atDay(number)
                                    val marker = markers[date]
                                    val label = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale))
                                    TextButton({ select(date) }, Modifier.size(42.dp).semantics {
                                        selected = date == day
                                        contentDescription = label
                                        if (marker != null) stateDescription = appText(
                                            if (marker == CalendarMarker.SUMMARY) R.string.memory_daily_summary else R.string.j_has_content)
                                    }, enabled = date <= today, shape = CircleShape, contentPadding = PaddingValues(0.dp),
                                        colors = ButtonDefaults.textButtonColors(
                                            containerColor = if (date == day) palette.primary else Color.Transparent,
                                            contentColor = when (date) {
                                                day -> palette.onPrimary
                                                today -> palette.primary
                                                else -> palette.onSurface
                                            })) {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                            Text(number.toString())
                                            if (marker != null) {
                                                val color = if (date == day) palette.onPrimary else if (marker == CalendarMarker.SUMMARY) palette.tertiary else palette.primary
                                                Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp)
                                                    .size(5.dp).background(color, CircleShape))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (day != today || month != YearMonth.from(today)) {
                    TextButton({ select(today) }, Modifier.align(Alignment.CenterHorizontally)) {
                        Text(appText(R.string.j_today_back))
                    }
                }
            }
        }
    }
    val monday = day.minusDays(day.dayOfWeek.value - 1L)
    Row(Modifier.fillMaxWidth().testTag("journal_week").padding(top=9.dp,bottom=15.dp),horizontalArrangement=columnSpacing) {
        repeat(7) {
            val d = monday.plusDays(it.toLong())
            Surface({ onSelect(d) },Modifier.weight(1f),shape=RoundedCornerShape(20.dp),
                color=if(d==day) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface) {
                Column(Modifier.fillMaxWidth().heightIn(min=60.dp),horizontalAlignment=Alignment.CenterHorizontally,
                    verticalArrangement=Arrangement.spacedBy(4.dp,Alignment.CenterVertically)) {
                    Text(d.dayOfWeek.getDisplayName(TextStyle.NARROW,locale),fontSize=12.sp,lineHeight=19.sp,
                        color=if(d==day) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(d.dayOfMonth.toString(),fontSize=16.sp,lineHeight=25.sp)
                }
            }
        }
    }
}
