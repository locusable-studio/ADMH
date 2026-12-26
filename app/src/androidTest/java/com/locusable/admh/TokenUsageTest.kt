package com.locusable.admh

import android.database.sqlite.SQLiteDatabase
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.data.createTokenUsageTables
import com.locusable.admh.data.readTokenUsage
import com.locusable.admh.domain.usage.TokenUsageCategory
import com.locusable.admh.domain.usage.TokenUsagePeriod
import com.locusable.admh.domain.usage.TokenUsageReport
import com.locusable.admh.domain.usage.TokenUsageTotals
import com.locusable.admh.domain.usage.compactTokenCount
import com.locusable.admh.ui.settings.TokenUsagePage
import com.locusable.admh.ui.settings.TokenUsageBreakdown
import com.locusable.admh.ui.theme.AdmhTheme
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TokenUsageTest {
    @get:Rule val compose = createComposeRule()

    private val today = LocalDate.of(2026, 3, 10)
    private val zone = ZoneId.of("America/Los_Angeles")

    @Test fun tokenUsageInitiallyShowsTheDayAndAllowsChangingPeriod() {
        compose.setContent { AdmhTheme { TokenUsagePage(PaddingValues()) } }
        compose.onNodeWithText(appText(R.string.token_usage_day)).assertIsSelected()
        compose.onNodeWithText(appText(R.string.token_usage_month)).performClick().assertIsSelected()
    }

    @Test fun rejectedCallsDoNotProduceFictitiousCountsOrRevealServerMessages() {
        val error = com.locusable.admh.ai.AiHttpException(401, "private response")
        assertEquals(appText(R.string.model_auth_error), com.locusable.admh.ui.settings.connectionFailure(error))
        assertEquals("sample", com.locusable.admh.ai.bearerToken(" Bearer sample "))
        val report = usageDatabase().use { db ->
            db.record(today)
            db.report(TokenUsagePeriod.DAY)
        }
        val date = DateTimeFormatter.ISO_LOCAL_DATE
        compose.setContent {
            AdmhTheme { Column { TokenUsageBreakdown(report, TokenUsagePeriod.DAY, today, Locale.US, date, date) } }
        }
        compose.onNodeWithText(appText(R.string.token_usage_empty)).assertExists()
        compose.onNodeWithText(appText(R.string.token_usage_share)).assertDoesNotExist()
        compose.onNodeWithText(appText(R.string.token_usage_requests, 1L)).assertDoesNotExist()
    }

    @Test fun emptyPeriodAndReportedZeroShowTheSameEmptyState() {
        val report = mutableStateOf(TokenUsageReport(emptyMap(), emptyList()))
        val date = DateTimeFormatter.ISO_LOCAL_DATE
        compose.setContent {
            AdmhTheme { Column { TokenUsageBreakdown(report.value, TokenUsagePeriod.DAY, today, Locale.US, date, date) } }
        }
        compose.onNodeWithText(appText(R.string.token_usage_empty)).assertExists()
        compose.onNodeWithText(appText(R.string.token_usage_share)).assertDoesNotExist()
        compose.runOnIdle {
            val usage = TokenUsageTotals(total = 0, requests = 1)
            report.value = TokenUsageReport(mapOf(TokenUsageCategory.MEMORIES to usage), emptyList())
        }
        compose.onNodeWithText(appText(R.string.token_usage_empty)).assertExists()
        compose.onNodeWithText(appText(R.string.token_usage_share)).assertDoesNotExist()
        compose.onNodeWithText(appText(R.string.token_usage_requests, 1L)).assertDoesNotExist()
    }

    @Test fun alternateUsageNamesAreCounted() {
        val usage = org.json.JSONObject().put("prompt_tokens", 17).put("completion_tokens", 8).put("prompt_cache_hit_tokens", 10)
        val entry = com.locusable.admh.ai.ResponseUsage.entry(org.json.JSONObject(), org.json.JSONObject().put("usage", usage))
        assertEquals(17L, entry.getLong("inputTokens"))
        assertEquals(8L, entry.getLong("outputTokens"))
        assertEquals(10L, entry.getLong("cachedInputTokens"))
    }

    @Test fun monthlyBucketsClipToTheMonthAndUseLocalMidnightAcrossDst() {
        usageDatabase().use { db ->
            val first = today.withDayOfMonth(1)
            val monday = first.plusDays(8)
            db.record(first, total = 990L, fromStartMillis = -1)
            db.record(first, input = 85L, output = 15L, cached = 12L, total = 100L)
            db.record(monday, input = 60L, output = 30L, fromStartMillis = -1)
            db.record(monday, TokenUsageCategory.MEMORIES, total = 250L)
            db.record(today, TokenUsageCategory.DAILY_SUMMARY)
            db.record(today.plusDays(1), total = 700L)
            db.record(first.plusMonths(1), total = 900L)

            val report = db.report(TokenUsagePeriod.MONTH)
            assertEquals(listOf(1, 2, 9, 16, 23, 30), report.buckets.map { it.range.start.dayOfMonth })
            assertEquals(listOf(2, 9, 16, 23, 30, 1), report.buckets.map { it.range.endExclusive.dayOfMonth })
            assertEquals(listOf(100L, 90L, 250L, 0L, 0L, 0L), report.buckets.map { it.total })
            assertEquals(440L, report.total.total)
            assertEquals(4L, report.total.requests)
            assertEquals(12L, report.total.cachedInput)
            assertEquals(2L, report.total.incomplete)
            assertNull(report.categories.getValue(TokenUsageCategory.DAILY_SUMMARY).total)
            assertNull(db.report(TokenUsagePeriod.DAY).total.total)
            assertEquals(1430L, db.report(TokenUsagePeriod.ALL).total.total)
        }
    }

    @Test fun weeklyAndYearlyBucketsIncludeEveryCalendarSlot() {
        usageDatabase().use { db ->
            db.record(today.minusDays(2), total = 900L)
            db.record(today.minusDays(1), total = 1_200L)
            db.record(today)
            db.record(today.plusDays(1), total = 4_000L)
            val week = db.report(TokenUsagePeriod.WEEK)
            assertEquals(today.minusDays(1), week.buckets.first().range.start)
            assertEquals(listOf(1_200L, null, 0L, 0L, 0L, 0L, 0L), week.buckets.map { it.total })
            assertEquals(1_200L, week.total.total)
            val year = db.report(TokenUsagePeriod.YEAR)
            assertEquals((1..12).toList(), year.buckets.map { it.range.start.monthValue })
            assertEquals(2_100L, year.buckets[2].total)
            assertEquals(year.total.total, year.buckets.sumOf { it.total ?: 0L })
            assertTrue(db.report(TokenUsagePeriod.DAY).buckets.isEmpty())
            assertTrue(db.report(TokenUsagePeriod.ALL).buckets.isEmpty())
        }
    }

    @Test fun selectingAColumnDoesNotChangeThePeriodTotalOrShares() {
        val (monthReport, dayReport) = usageDatabase().use { db ->
            db.record(today.withDayOfMonth(1), input = 1_000L, output = 200L)
            db.record(today.withDayOfMonth(4), TokenUsageCategory.MEMORIES, input = 700L, output = 100L)
            db.record(today, total = 0L)
            db.report(TokenUsagePeriod.MONTH) to db.report(TokenUsagePeriod.DAY)
        }
        val period = mutableStateOf(TokenUsagePeriod.MONTH)
        val date = DateTimeFormatter.ISO_LOCAL_DATE
        compose.setContent {
            AdmhTheme {
                Column {
                    val report = if (period.value == TokenUsagePeriod.MONTH) monthReport else dayReport
                    TokenUsageBreakdown(report, period.value, today, Locale.US, date, date)
                }
            }
        }

        val first = appText(R.string.token_usage_bucket_value, "1.2K")
        val second = appText(R.string.token_usage_bucket_value, "800")
        val secondRange = appText(R.string.token_usage_date_range, "2026-03-02", "2026-03-08")
        val futureRange = appText(R.string.token_usage_date_range, "2026-03-16", "2026-03-22")
        compose.onNodeWithText(first).assertExists()
        compose.onNodeWithContentDescription("$futureRange, ${appText(R.string.token_usage_future)}").assertIsNotEnabled()
        compose.onNodeWithContentDescription("$secondRange, $second").performClick().assertIsSelected()
        compose.onNodeWithText(second).assertExists()
        compose.onNodeWithText("2K").assertExists()
        compose.onNodeWithText("60%").assertDoesNotExist()
        compose.onNodeWithText("40%").assertDoesNotExist()
        compose.runOnIdle { period.value = TokenUsagePeriod.DAY }
        compose.onNodeWithContentDescription("$secondRange, $second").assertDoesNotExist()
    }

    @Test fun partialReportShowsOnlyMeasuredValues() {
        val usage = TokenUsageTotals(input = 1500L, total = 2000L, requests = 1)
        val report = TokenUsageReport(mapOf(TokenUsageCategory.CONVERSATION to usage), emptyList())
        val date = DateTimeFormatter.ISO_LOCAL_DATE
        compose.setContent {
            AdmhTheme {
                Column { TokenUsageBreakdown(report, TokenUsagePeriod.DAY, today, Locale.US, date, date) }
            }
        }
        compose.onNodeWithText("1.5K").assertExists()
        compose.onNodeWithText(appText(R.string.token_usage_output_label)).assertDoesNotExist()
        compose.onNodeWithText(appText(R.string.token_usage_cached_label)).assertDoesNotExist()
        compose.onNodeWithText(appText(R.string.token_usage_unreported), substring = true).assertDoesNotExist()
    }

    @Test fun tokenCountsUseLocalizedCompactUnits() {
        assertEquals("999", compactTokenCount(999L, Locale.US))
        assertEquals("12.4K", compactTokenCount(12_400L, Locale.US))
        assertEquals("1M", compactTokenCount(999_950L, Locale.US))
        assertEquals("1,2M", compactTokenCount(1_200_000L, Locale.FRANCE))
    }

    private fun usageDatabase() = SQLiteDatabase.create(null).apply { createTokenUsageTables() }

    private fun SQLiteDatabase.report(period: TokenUsagePeriod) = readTokenUsage(period, period.range(today, 0L), today, zone)

    private fun SQLiteDatabase.record(
        date: LocalDate,
        category: TokenUsageCategory = TokenUsageCategory.CONVERSATION,
        input: Long? = null,
        output: Long? = null,
        cached: Long? = null,
        total: Long? = null,
        fromStartMillis: Long = 0,
    ) {
        val at = date.atStartOfDay(zone).toInstant().toEpochMilli() + fromStartMillis
        execSQL("INSERT INTO token_usage(at,category,input_tokens,output_tokens,cached_tokens,total_tokens) VALUES (?, ?, ?, ?, ?, ?)", arrayOf<Any?>(at, category.name, input, output, cached, total))
    }
}
