package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.agent.ContextTokens
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.memory.DailyMemoryBatch
import org.json.JSONArray
import org.json.JSONObject

internal const val DAILY_OVERVIEW_MAX_TOKENS = 4096
private const val DAILY_OVERVIEW_ITEMS_PER_KIND = 24

internal suspend fun dailyReviewOverview(context: Context, batch: DailyMemoryBatch): JSONObject {
    val cards = CardRepository.list(context).asSequence().filter {
        it.intakeComplete && !it.archived && batch.day.contains(it.createdAt) && it.createdAt <= batch.cutoff
    }.sortedWith(compareByDescending<CardRecord> { it.createdAt }.thenByDescending { it.id })
        .take(DAILY_OVERVIEW_ITEMS_PER_KIND).map {
            JSONObject().put("id", it.id).put("title", it.title.take(160)).put("category", it.category)
                .put("created_at", it.createdAt).put("text", it.text.take(600)).put("truncated", it.text.length > 600)
                .put("sources", JSONArray(it.memorySources.take(8)))
        }.toList()
    val topics = SessionStore.locked(context) { db ->
        val page = MemoryTopicTools.search(db, "", batch.day.start, minOf(batch.day.end, batch.cutoff), 0, DAILY_OVERVIEW_ITEMS_PER_KIND)
        val rows = page.getJSONArray("topics")
        List(rows.length()) { index -> rows.getJSONObject(index).apply {
            put("title", getString("title").take(160))
            put("summary", getString("summary").take(600))
        } }
    }
    return boundedDailyOverview(cards, topics)
}

internal fun boundedDailyOverview(cards: List<JSONObject>, topics: List<JSONObject>): JSONObject {
    if (cards.isEmpty() && topics.isEmpty()) return JSONObject()
    val cardItems = JSONArray()
    val topicItems = JSONArray()
    val overview = JSONObject().put("cards", cardItems).put("topics", topicItems)
    var remaining = DAILY_OVERVIEW_MAX_TOKENS - ContextTokens.count(JSONObject.quote(overview.toString()))
    val added = mutableListOf<JSONArray>()
    fun addIfFits(items: JSONArray, item: JSONObject?) {
        if (item == null || remaining <= 0) return
        // Account for JSON escaping and a separator without tokenizing all earlier items again.
        val cost = ContextTokens.count(JSONObject.quote(item.toString())) + 1
        if (cost > remaining) return
        remaining -= cost
        items.put(item)
        added += items
    }
    repeat(minOf(DAILY_OVERVIEW_ITEMS_PER_KIND, maxOf(cards.size, topics.size))) { index ->
        addIfFits(cardItems, cards.getOrNull(index))
        addIfFits(topicItems, topics.getOrNull(index))
    }
    // Verify the exact combined size; tokenizer boundaries can differ in the complete string.
    while (added.isNotEmpty() && ContextTokens.count(JSONObject.quote(overview.toString())) > DAILY_OVERVIEW_MAX_TOKENS) {
        val items = added.removeAt(added.lastIndex)
        items.remove(items.length() - 1)
    }
    return if (added.isEmpty()) JSONObject() else overview
}

internal suspend fun processDailySummaryPrefix(
    original: DailyMemoryBatch,
    process: suspend (DailyMemoryBatch) -> Unit,
) {
    var overview = original.overview
    processSummaryPrefix(original.rows.size) { size ->
        val batch = if (size == original.rows.size) original else original.copy(rows = original.rows.take(size), last = false)
        try {
            process(batch.copy(overview = overview))
        } catch (error: Exception) {
            if (overview.length() == 0 || !error.isMemoryContextLimit()) throw error
            // Preserve all transcript evidence when only the optional overview prevents the request.
            overview = JSONObject()
            process(batch.copy(overview = overview))
        }
    }
}
