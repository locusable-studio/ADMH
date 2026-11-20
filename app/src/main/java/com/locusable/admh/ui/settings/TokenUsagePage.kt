package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.locusable.admh.AppLanguage
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.TokenUsageStore
import com.locusable.admh.domain.usage.TokenUsageCategory
import com.locusable.admh.domain.usage.TokenUsagePeriod
import com.locusable.admh.domain.usage.TokenUsageTotals
import com.locusable.admh.domain.usage.compactTokenCount
import com.locusable.admh.ui.components.AppSectionTabs
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException

@Composable
internal fun TokenUsagePage(padding: PaddingValues) {
    val context = LocalContext.current
    val revision by TokenUsageStore.changes.collectAsState()
    var period by rememberSaveable { mutableStateOf(TokenUsagePeriod.DAY) }
    var offset by rememberSaveable { mutableLongStateOf(0L) }
    val zone = ZoneId.systemDefault()
    val range = period.range(LocalDate.now(zone), offset)
    val locale = AppLanguage.locale()
    val date = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    SettingsPage(appText(R.string.token_usage), padding, fixedHeader = {
        AppSectionTabs(
            labels = TokenUsagePeriod.entries.map { appText(it.label()) },
            selectedIndex = period.ordinal,
            onSelect = { index ->
                val option = TokenUsagePeriod.entries[index]
                if (period != option) {
                    period = option
                    offset = 0
                }
            },
        )
        if (range != null) {
            val lastDay = range.endExclusive.minusDays(1)
            val label = if (lastDay == range.start) date.format(range.start)
                else appText(R.string.token_usage_date_range, date.format(range.start), date.format(lastDay))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { offset++ }) {
                    Icon(painterResource(R.drawable.ic_chevron), appText(R.string.token_usage_previous), Modifier.rotate(180f))
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(label, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { offset-- }, enabled = offset > 0) {
                    Icon(painterResource(R.drawable.ic_chevron), appText(R.string.token_usage_next))
                }
            }
        }
    }) {
        key(period, offset, zone) {
            val result by produceState<Result<Map<TokenUsageCategory, TokenUsageTotals>>?>(null, context, revision, range) {
                value = try {
                    Result.success(TokenUsageStore.totals(context, range, zone))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Result.failure(error)
                }
            }
            val totals = result?.getOrNull()
            when {
                result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                totals == null -> Text(appText(R.string.token_usage_error), color = MaterialTheme.colorScheme.error)
                totals.isEmpty() -> Text(appText(R.string.token_usage_empty),
                    modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> TokenUsageBreakdown(totals) { compactTokenCount(it, locale) }
            }
        }
    }
}

@Composable
private fun TokenUsageBreakdown(totals: Map<TokenUsageCategory, TokenUsageTotals>, format: (Long) -> String) {
    val total = totals.values.fold(TokenUsageTotals(), TokenUsageTotals::plus)
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = settingsContainerColor())) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(appText(R.string.token_usage_total), style = MaterialTheme.typography.labelLarge, color = secondary)
            Text(format(total.total), style = MaterialTheme.typography.headlineLarge)
            Text(appText(R.string.token_usage_requests, total.requests), style = MaterialTheme.typography.bodySmall, color = secondary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(appText(R.string.token_usage_input, format(total.input)), style = MaterialTheme.typography.bodySmall, color = secondary)
                Text(appText(R.string.token_usage_output, format(total.output)), style = MaterialTheme.typography.bodySmall, color = secondary)
                Text(appText(R.string.token_usage_cached, format(total.cachedInput)), style = MaterialTheme.typography.bodySmall, color = secondary)
            }
        }
    }
    SettingsGroup {
        TokenUsageCategory.entries.forEach { category ->
            val usage = totals[category] ?: TokenUsageTotals()
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = settingsContainerColor())) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(appText(category.label()), style = MaterialTheme.typography.bodyMedium)
                        if (usage.requests > 0) Text(
                            appText(R.string.token_usage_io, format(usage.input), format(usage.output)),
                            style = MaterialTheme.typography.bodySmall, color = secondary,
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(format(usage.total), style = MaterialTheme.typography.titleMedium)
                        if (usage.requests > 0) Text(appText(R.string.token_usage_requests, usage.requests),
                            style = MaterialTheme.typography.bodySmall, color = secondary)
                    }
                }
            }
        }
    }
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
    TokenUsageCategory.TOPICS -> R.string.token_usage_topics
    TokenUsageCategory.MEMORIES -> R.string.token_usage_memories
    TokenUsageCategory.DAILY_SUMMARY -> R.string.token_usage_daily_summary
    TokenUsageCategory.COMPACTION -> R.string.token_usage_compaction
    TokenUsageCategory.OTHER -> R.string.token_usage_other
}
