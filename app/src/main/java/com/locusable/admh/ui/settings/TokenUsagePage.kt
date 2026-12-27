package com.locusable.admh.ui.settings

import android.text.format.DateFormat.getBestDateTimePattern
import android.icu.text.DateIntervalFormat
import android.icu.util.DateInterval
import android.icu.util.TimeZone
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.locusable.admh.AppLanguage
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.TokenUsageStore
import com.locusable.admh.domain.usage.TokenUsageBucket
import com.locusable.admh.domain.usage.TokenUsageCategory
import com.locusable.admh.domain.usage.TokenUsagePeriod
import com.locusable.admh.domain.usage.TokenUsageRange
import com.locusable.admh.domain.usage.TokenUsageReport
import com.locusable.admh.domain.usage.TokenUsageTotals
import com.locusable.admh.domain.usage.compactTokenCount
import com.locusable.admh.ui.components.AppEmptyState
import com.locusable.admh.ui.components.AppShapes
import com.locusable.admh.ui.components.AppFilterTabs
import com.locusable.admh.ui.components.AppProgress
import com.locusable.admh.ui.components.choiceFeedback
import java.text.NumberFormat
import java.text.FieldPosition
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException

@Composable
internal fun TokenUsagePage(padding: PaddingValues) {
    val context = LocalContext.current
    val revision by TokenUsageStore.changes.collectAsState()
    var period by rememberSaveable { mutableStateOf(TokenUsagePeriod.DAY) }
    var offset by rememberSaveable { mutableLongStateOf(0L) }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val range = period.range(today, offset)
    val locale = AppLanguage.locale()
    val date = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    val month = remember(locale) { DateTimeFormatter.ofPattern(getBestDateTimePattern(locale, "yMMMM"), locale) }
    val year = remember(locale) { DateTimeFormatter.ofPattern(getBestDateTimePattern(locale, "y"), locale) }
    val scroll = key(period, offset) { rememberScrollState() }
    SettingsPage(appText(R.string.token_usage), padding, scroll, fixedHeader = {
        AppFilterTabs(TokenUsagePeriod.entries.map { appText(it.label()) }, period.ordinal) { index ->
            if (period.ordinal != index) {
                period = TokenUsagePeriod.entries[index]
                offset = 0
            }
        }
        if (range != null) {
            val label = when (period) {
                TokenUsagePeriod.MONTH -> month.format(range.start)
                TokenUsagePeriod.YEAR -> year.format(range.start)
                TokenUsagePeriod.WEEK -> compactWeek(range, today, locale)
                else -> range.label(date)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { offset++ }) {
                    Icon(painterResource(R.drawable.ic_chevron), appText(R.string.token_usage_previous), Modifier.rotate(180f))
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(label, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { offset-- }, enabled = offset > 0) {
                    Icon(painterResource(R.drawable.ic_chevron), appText(R.string.token_usage_next))
                }
            }
        }
    }) {
        key(period, offset, zone) {
            val result by produceState<Result<TokenUsageReport>?>(null, context, revision, range, today) {
                value = try {
                    Result.success(TokenUsageStore.report(context, period, range, today, zone))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Result.failure(error)
                }
            }
            val report = result?.getOrNull()
            when {
                result == null -> AppProgress(waiting = true)
                report == null -> Text(appText(R.string.token_usage_error), color = MaterialTheme.colorScheme.error)
                else -> TokenUsageBreakdown(report, period, today, locale, date, month)
            }
        }
    }
}

@Composable
internal fun TokenUsageBreakdown(
    report: TokenUsageReport,
    period: TokenUsagePeriod,
    today: LocalDate,
    locale: Locale,
    date: DateTimeFormatter,
    month: DateTimeFormatter,
) {
    val total = report.total
    val colors = MaterialTheme.colorScheme
    val cardColors = CardDefaults.cardColors(containerColor = settingsContainerColor())
    val cardBorder = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .54f))
    if ((total.total ?: 0L) == 0L) {
        OutlinedCard(Modifier.fillMaxWidth(), shape = AppShapes.container, colors = cardColors, border = cardBorder) {
            AppEmptyState(appText(R.string.token_usage_empty), icon = R.drawable.ic_ledger, verticalPadding = 24.dp)
        }
        return
    }
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val dark = settingsContainerColor().luminance() < 0.5f
    val format: (Long?) -> String = { value ->
        when {
            value == null -> appText(R.string.token_usage_unreported)
            else -> compactTokenCount(value, locale)
        }
    }
    OutlinedCard(Modifier.fillMaxWidth(), shape = AppShapes.container, colors = cardColors, border = cardBorder) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsLabel(appText(R.string.token_usage_total), Modifier.padding(end = 8.dp).alignByBaseline())
                Text(appText(R.string.token_usage_requests, total.requests), Modifier.alignByBaseline(),
                    style = MaterialTheme.typography.labelMedium, color = secondary)
            }
            Text(format(total.total), style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.primary)
            if (total.input != null || total.output != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (total.input != null) TokenUsageMetric(appText(R.string.token_usage_input_label), format(total.input), Modifier.weight(1f))
                    if (total.output != null) TokenUsageMetric(appText(R.string.token_usage_output_label), format(total.output), Modifier.weight(1f))
                }
            }
            if (total.cachedInput != null) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(appText(R.string.token_usage_cached_label), Modifier.padding(end = 8.dp).alignByBaseline(),
                        style = MaterialTheme.typography.bodySmall, color = secondary)
                    Text(format(total.cachedInput), Modifier.alignByBaseline(), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
    if (report.buckets.isNotEmpty()) {
        OutlinedCard(Modifier.fillMaxWidth(), shape = AppShapes.container, colors = cardColors, border = cardBorder) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(appText(R.string.token_usage_trend), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
                TokenUsageTrend(report.buckets, period, today, locale, date, month, format)
            }
        }
    }
    OutlinedCard(Modifier.fillMaxWidth(), shape = AppShapes.container, colors = cardColors, border = cardBorder) {
        TokenUsageShare(report.categories, total.total, dark, format)
    }
}

@Composable
private fun TokenUsageMetric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium)
    }

}

@Composable
private fun TokenUsageTrend(
    buckets: List<TokenUsageBucket>,
    period: TokenUsagePeriod,
    today: LocalDate,
    locale: Locale,
    date: DateTimeFormatter,
    month: DateTimeFormatter,
    format: (Long?) -> String,
) {
    val colors = MaterialTheme.colorScheme
    val barColor = colors.primary.copy(alpha = .55f)
    val selectedColor = colors.primary
    val labels = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    val elapsed = buckets.indices.filter { buckets[it].range.start <= today }
    var selection by rememberSaveable { mutableStateOf<Int?>(null) }
    val activeIndex = selection?.takeIf { it in elapsed }
        ?: elapsed.maxByOrNull { buckets[it].total ?: Long.MIN_VALUE } ?: return
    val active = buckets[activeIndex]
    val maximum = (elapsed.mapNotNull { buckets[it].total }.maxOrNull() ?: 0L).toDouble()
    val interval = maxOf(maximum / 3, 1.0)
    val magnitude = 10.0.pow(floor(log10(interval)))
    val step = listOf(1, 2, 5, 10).first { it * magnitude >= interval } * magnitude
    val chartTop = step * 3
    val styles = MaterialTheme.typography
    val edge = with(LocalDensity.current) { styles.labelSmall.lineHeight.toDp() / 2 }
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val chartHeight = 112.dp * fontScale
    val columnWidth = when (period) {
        TokenUsagePeriod.YEAR -> 22.dp
        TokenUsagePeriod.MONTH -> 44.dp
        else -> 34.dp
    } * fontScale

    fun label(bucket: TokenUsageBucket) = if (period == TokenUsagePeriod.YEAR) month.format(bucket.range.start)
        else bucket.range.label(date)

    fun value(bucket: TokenUsageBucket): String {
        if (bucket.range.start > today) return appText(R.string.token_usage_future)
        val count = bucket.total ?: return appText(R.string.token_usage_unreported)
        val formatted = appText(R.string.token_usage_bucket_value, format(count))
        return if (bucket.range.endExclusive > today.plusDays(1)) {
            appText(R.string.token_usage_bucket_status, formatted, appText(R.string.token_usage_in_progress))
        } else formatted
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.height(chartHeight).clearAndSetSemantics {},
                verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.End) {
                for (tick in 3 downTo 0) {
                    Text(format((step * tick).roundToLong()), style = styles.labelSmall, color = colors.onSurfaceVariant)
                }
            }
            BoxWithConstraints(Modifier.weight(1f)) {
                val plotWidth = maxOf(maxWidth, columnWidth * buckets.size)
                val plotScroll = rememberScrollState()
                val density = LocalDensity.current
                val viewport = with(density) { maxWidth.roundToPx() }
                val column = with(density) { plotWidth.toPx() / buckets.size }
                LaunchedEffect(activeIndex, viewport, column) {
                    val start = (activeIndex * column).toInt()
                    val end = ((activeIndex + 1) * column).toInt()
                    if (start < plotScroll.value || end > plotScroll.value + viewport) {
                        plotScroll.scrollTo(((start + end - viewport) / 2).coerceAtLeast(0))
                    }
                }
                Box(Modifier.horizontalScroll(plotScroll).width(plotWidth)) {
                    Canvas(Modifier.fillMaxWidth().height(chartHeight)) {
                        val inset = edge.toPx()
                        for (line in 0..3) {
                            val y = inset + (size.height - inset * 2) * line / 3
                            drawLine(if (line == 3) colors.outline.copy(alpha = .65f) else colors.outlineVariant,
                                Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
                        }
                    }
                    Row(Modifier.fillMaxWidth().selectableGroup()) {
                        buckets.forEachIndexed { index, bucket ->
                            val enabled = index in elapsed
                            val selected = index == activeIndex
                            val count = bucket.total
                            val description = "${label(bucket)}, ${value(bucket)}"
                            val day = bucket.range.start
                            val axisLabel = when (period) {
                                TokenUsagePeriod.WEEK -> day.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
                                TokenUsagePeriod.MONTH -> {
                                    val first = labels.format(day.dayOfMonth)
                                    val last = labels.format(bucket.range.endExclusive.minusDays(1).dayOfMonth)
                                    if (first == last) first else "$first–$last"
                                }
                                else -> labels.format(day.monthValue)
                            }
                            val source = remember { MutableInteractionSource() }
                            val pressed by source.collectIsPressedAsState()
                            val tint = when {
                                pressed -> colors.primary.copy(alpha = .8f)
                                selected -> selectedColor
                                else -> barColor
                            }
                            Column(Modifier.weight(1f).choiceFeedback(selected, enabled,
                                highlightSelection = false, source = source) { selection = index }
                                .semantics { contentDescription = description },
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.fillMaxWidth().height(chartHeight).padding(bottom = edge),
                                    contentAlignment = Alignment.BottomCenter) {
                                    if (enabled) when (count) {
                                        null -> Box(Modifier.size(6.dp).background(if (selected || pressed) tint else colors.outline, RoundedCornerShape(3.dp)))
                                        0L -> Box(Modifier.width(8.dp).height(1.dp)
                                            .background(if (selected || pressed) tint else colors.outline))
                                        else -> Box(Modifier.padding(horizontal = 3.dp).width(24.dp)
                                            .height((chartHeight - edge * 2) * (count / chartTop).toFloat())
                                            .background(tint,
                                                RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)))
                                    }
                                }
                                Text(axisLabel, Modifier.padding(top = 2.dp).clearAndSetSemantics {},
                                    style = styles.labelSmall, textAlign = TextAlign.Center, maxLines = 1, softWrap = false,
                                    fontWeight = FontWeight.Medium,
                                    color = when {
                                        selected -> colors.primary
                                        pressed -> colors.onSurface
                                        enabled -> colors.onSurfaceVariant
                                        else -> colors.outline
                                    })
                            }
                        }
                    }
                }
            }
        }
        FlowRow(Modifier.fillMaxWidth().background(colors.primaryContainer.copy(alpha = .4f), AppShapes.control)
            .padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label(active), Modifier.padding(end = 8.dp).alignByBaseline(), style = styles.bodySmall, color = colors.onSurfaceVariant)
            Text(value(active), Modifier.alignByBaseline(), style = styles.labelMedium, fontWeight = FontWeight.SemiBold,
                color = colors.onPrimaryContainer)
        }
    }
}

@Composable
private fun TokenUsageShare(
    categories: Map<TokenUsageCategory, TokenUsageTotals>,
    total: Long?,
    dark: Boolean,
    format: (Long?) -> String,
) {
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val palette = if (dark) DarkUsageColors else LightUsageColors
    val entries = TokenUsageCategory.entries.mapNotNull { category -> categories[category]?.let { category to it } }
    val markerTop = with(LocalDensity.current) { (MaterialTheme.typography.bodyMedium.lineHeight.toDp() / 2 - 5.dp).coerceAtLeast(0.dp) }
    Column(Modifier.padding(16.dp)) {
        Text(appText(R.string.token_usage_share), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
        if (total != null && total > 0L) {
            val segments = entries.filter { (_, usage) -> (usage.total ?: 0L) > 0L }
            Spacer(Modifier.height(10.dp))
            Canvas(Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(4.dp))) {
                val gap = 2.dp.toPx()
                val width = size.width - gap * (segments.size - 1)
                var x = 0f
                segments.forEach { (category, usage) ->
                    val segment = width * (checkNotNull(usage.total).toDouble() / total).toFloat()
                    drawRect(palette[category.ordinal], topLeft = Offset(x, 0f), size = Size(segment, size.height))
                    x += segment + gap
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        entries.forEach { (category, usage) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                Box(Modifier.padding(top = markerTop).size(10.dp).background(palette[category.ordinal], RoundedCornerShape(3.dp)))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(appText(category.label()), Modifier.weight(1f).alignByBaseline(),
                            style = MaterialTheme.typography.bodyMedium)
                        Text(format(usage.total), Modifier.alignByBaseline(), style = MaterialTheme.typography.titleSmall)
                    }
                    val details = when {
                        usage.input != null && usage.output != null -> appText(R.string.token_usage_io, format(usage.input), format(usage.output))
                        usage.input != null -> "${appText(R.string.token_usage_input_label)} ${format(usage.input)}"
                        usage.output != null -> "${appText(R.string.token_usage_output_label)} ${format(usage.output)}"
                        else -> null
                    }
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (details != null) Text(details, Modifier.padding(end = 12.dp),
                            style = MaterialTheme.typography.bodySmall, color = secondary)
                        Text(appText(R.string.token_usage_requests, usage.requests),
                            style = MaterialTheme.typography.bodySmall, color = secondary)
                    }
                }
            }
        }
    }
}

private val LightUsageColors = listOf(
    Color(0xFF5484BF), Color(0xFFCA875E), Color(0xFF509B8D), Color(0xFFB99B50), Color(0xFFAA799F), Color(0xFF829372),
)
private val DarkUsageColors = listOf(
    Color(0xFF7DA8DF), Color(0xFFD79770), Color(0xFF6DB0A1), Color(0xFFC9AB65), Color(0xFFC295B9), Color(0xFFA1B18E),
)

private fun compactWeek(range: TokenUsageRange, today: LocalDate, locale: Locale): String {
    val last = range.endExclusive.minusDays(1)
    val skeleton = if (range.start.year == today.year && last.year == today.year) "MMMd" else "yMMMd"
    val formatter = DateIntervalFormat.getInstance(skeleton, locale).apply { timeZone = TimeZone.getTimeZone("UTC") }
    fun LocalDate.utc() = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    return formatter.format(DateInterval(range.start.utc(), last.utc()), StringBuffer(), FieldPosition(0)).toString()
}

private fun TokenUsageRange.label(date: DateTimeFormatter): String {
    val last = endExclusive.minusDays(1)
    return if (start == last) date.format(start)
        else appText(R.string.token_usage_date_range, date.format(start), date.format(last))
}

private fun TokenUsagePeriod.label(): Int = when (this) {
    TokenUsagePeriod.DAY -> R.string.token_usage_day
    TokenUsagePeriod.WEEK -> R.string.token_usage_week
    TokenUsagePeriod.MONTH -> R.string.token_usage_month
    TokenUsagePeriod.YEAR -> R.string.token_usage_year
    TokenUsagePeriod.ALL -> R.string.token_usage_all
}

private fun TokenUsageCategory.label(): Int = when (this) {
    TokenUsageCategory.CONVERSATION -> R.string.token_usage_conversation
    TokenUsageCategory.MEMORIES -> R.string.token_usage_memories
    TokenUsageCategory.EVENT_REVIEW -> R.string.token_usage_event_review
    TokenUsageCategory.BLOCK_LINKS -> R.string.token_usage_block_links
    TokenUsageCategory.DAILY_SUMMARY -> R.string.token_usage_daily_summary
    TokenUsageCategory.OTHER -> R.string.token_usage_other
}
