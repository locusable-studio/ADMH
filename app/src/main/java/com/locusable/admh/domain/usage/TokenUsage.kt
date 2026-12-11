package com.locusable.admh.domain.usage

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters.previousOrSame
import java.util.Locale

internal enum class TokenUsageCategory {
    CONVERSATION, TOPICS, MEMORIES, DAILY_SUMMARY, COMPACTION, OTHER;

    companion object {
        fun fromPurpose(purpose: String) = when (purpose) {
            "conversation", "conversation_tool_step", "background:review_authorization" -> CONVERSATION
            "background:partition_topics", "background:summarize_topic" -> TOPICS
            "background:extract_memories", "background:extract_conversation_memory",
            "background:consolidate_conversation_memory" -> MEMORIES
            "background:summarize_day" -> DAILY_SUMMARY
            "compaction" -> COMPACTION
            else -> OTHER
        }
    }
}

internal data class TokenUsageTotals(
    val input: Long? = null,
    val output: Long? = null,
    val cachedInput: Long? = null,
    val total: Long? = null,
    val requests: Long = 0,
    val incomplete: Long = 0,
) {
    operator fun plus(other: TokenUsageTotals) = TokenUsageTotals(
        input.addReported(other.input), output.addReported(other.output), cachedInput.addReported(other.cachedInput),
        total.addReported(other.total), requests + other.requests, incomplete + other.incomplete,
    )
}

private fun Long?.addReported(other: Long?): Long? = this?.plus(other ?: 0) ?: other

internal data class TokenUsageBucket(val range: TokenUsageRange, val usage: TokenUsageTotals) {
    val total: Long? get() = if (usage.requests == 0L) 0L else usage.total
}

internal data class TokenUsageReport(
    val categories: Map<TokenUsageCategory, TokenUsageTotals>,
    val buckets: List<TokenUsageBucket>,
) {
    val total = categories.values.fold(TokenUsageTotals(), TokenUsageTotals::plus)
}

internal data class TokenUsageRange(val start: LocalDate, val endExclusive: LocalDate)

internal enum class TokenUsagePeriod {
    DAY, WEEK, MONTH, YEAR, ALL;

    fun range(today: LocalDate, offset: Long): TokenUsageRange? = when (this) {
        DAY -> today.minusDays(offset).let { TokenUsageRange(it, it.plusDays(1)) }
        WEEK -> today.with(previousOrSame(DayOfWeek.MONDAY)).minusWeeks(offset)
            .let { TokenUsageRange(it, it.plusWeeks(1)) }
        MONTH -> today.withDayOfMonth(1).minusMonths(offset).let { TokenUsageRange(it, it.plusMonths(1)) }
        YEAR -> today.withDayOfYear(1).minusYears(offset).let { TokenUsageRange(it, it.plusYears(1)) }
        ALL -> null
    }

    fun buckets(range: TokenUsageRange?): List<TokenUsageRange> {
        if (range == null) return emptyList()
        val nextBoundary: (LocalDate) -> LocalDate = when (this) {
            WEEK -> { it -> it.plusDays(1) }
            MONTH -> { it -> it.with(previousOrSame(DayOfWeek.MONDAY)).plusWeeks(1) }
            YEAR -> { it -> it.plusMonths(1) }
            DAY, ALL -> return emptyList()
        }
        return buildList {
            var start = range.start
            while (start < range.endExclusive) {
                val end = minOf(nextBoundary(start), range.endExclusive)
                add(TokenUsageRange(start, end))
                start = end
            }
        }
    }
}

internal fun compactTokenCount(value: Long, locale: Locale): String {
    val suffixes = listOf("", "K", "M", "B", "T")
    var number = BigDecimal.valueOf(value)
    var unit = 0
    while (unit < suffixes.lastIndex && number.setScale(1, RoundingMode.HALF_UP) >= BigDecimal.valueOf(1000)) {
        number = number.movePointLeft(3)
        unit++
    }
    val formatter = NumberFormat.getNumberInstance(locale).apply {
        maximumFractionDigits = if (unit == 0) 0 else 1
        roundingMode = RoundingMode.HALF_UP
        isGroupingUsed = false
    }
    return formatter.format(number) + suffixes[unit]
}
