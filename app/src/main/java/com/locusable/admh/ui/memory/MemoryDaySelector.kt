package com.locusable.admh.ui.memory

import com.locusable.admh.domain.memory.CalendarDayStatus
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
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
    query: String, onQueryChange: (String) -> Unit,
    loadMarkers: suspend (YearMonth) -> Map<LocalDate, CalendarDayStatus>,
    onSelect: (LocalDate) -> Unit,
) {
    var searching by rememberSaveable { mutableStateOf(query.isNotEmpty()) }
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val closeSearch = {
        onQueryChange("")
        searching = false
        focusManager.clearFocus()
    }
    BackHandler(enabled = searching) { closeSearch() }
    LaunchedEffect(searching) { if (searching) focusRequester.requestFocus() }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var monthText by rememberSaveable(selected.toString()) { mutableStateOf(YearMonth.from(selected).toString()) }
    var anchorWidth by remember { mutableIntStateOf(0) }
    val popupWidth = with(LocalDensity.current) { anchorWidth.toDp() }
    val calendarRowHeight = maxOf(48.dp, (22 * LocalDensity.current.fontScale + 18).dp)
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
    Box(Modifier.fillMaxWidth().onSizeChanged { anchorWidth = it.width }) {
        Surface(shape=AppShapes.container,color=MaterialTheme.colorScheme.surface) {
            Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment=Alignment.CenterVertically) {
                if (searching) {
                    IconButton(onClick = { closeSearch() }) {
                        Box(Modifier.rotate(180f)) { AppIcon(R.drawable.ic_chevron, appText(R.string.collection_close_search)) }
                    }
                    BasicTextField(
                        value = query, onValueChange = onQueryChange,
                        modifier = Modifier.weight(1f).fillMaxHeight().focusRequester(focusRequester)
                            .semantics { contentDescription = appText(R.string.collection_search) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                        decorationBox = { input ->
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                                if (query.isEmpty()) Text(appText(R.string.collection_search),
                                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                input()
                            }
                        },
                    )
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        if (query.isNotEmpty()) IconButton(onClick = { onQueryChange("") }) {
                            AppIcon(R.drawable.ic_close, appText(R.string.clear_search))
                        }
                    }
                } else {
                    TextButton(onClick={ if (!expanded) monthText=YearMonth.from(selected).toString(); expanded=!expanded },
                        modifier=Modifier.weight(1f).height(48.dp), contentPadding = PaddingValues(horizontal = 12.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(selected.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)),
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            Spacer(Modifier.width(4.dp))
                            Box(Modifier.rotate(if(expanded) 270f else 90f)) {
                                AppIcon(R.drawable.ic_chevron,appText(if(expanded) R.string.memory_calendar_close else R.string.memory_calendar_open))
                            }
                        }
                    }
                    IconButton(onClick = { expanded = false; searching = true }) {
                        AppIcon(R.drawable.ic_search, appText(R.string.collection_search))
                    }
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
                                            contentDescription=date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale))
                                        },shape=CircleShape,contentPadding=PaddingValues(0.dp),
                                        colors=ButtonDefaults.textButtonColors(
                                            containerColor=if(date==selected) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent,
                                            contentColor=if(date==selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface)) {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                            Text(number.toString())
                                            markers[date]?.let { status ->
                                                Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp)
                                                    .size(5.dp).background(
                                                        if (status == CalendarDayStatus.SUMMARY) Color(0xFFE5AD24)
                                                        else Color(0xFF39A66B), CircleShape))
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
