package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.memory.MemoryTopicTools
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.DailyMemoryBatch
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import org.json.JSONArray
import org.json.JSONObject

internal data class DailyReviewMaterial(val overview: JSONObject, val tools: Map<String, ToolDefinition<JSONObject>>)

internal suspend fun dailyReviewMaterial(context: Context, batch: DailyMemoryBatch): DailyReviewMaterial {
    val cards = CardRepository.list(context).filter {
        it.intakeComplete && !it.archived && batch.day.contains(it.createdAt) && it.createdAt <= batch.cutoff
    }.sortedWith(compareBy({ it.createdAt }, { it.id })).associateBy { it.id }
    val topics = SessionStore.locked(context) { db ->
        val all = mutableListOf<JSONObject>()
        var offset = 0
        do {
            val page = MemoryTopicTools.search(db, "", batch.day.start, minOf(batch.day.end, batch.cutoff), offset, 20)
            val rows = page.getJSONArray("topics")
            for (i in 0 until rows.length()) all += rows.getJSONObject(i)
            offset = page.getInt("next_offset")
        } while (page.getBoolean("has_more"))
        all.sortedWith(compareBy({ it.getLong("started_at") }, { it.getString("id") }))
    }
    val topicIds = topics.map { it.getString("id") }.toSet()
    val overview = JSONObject().put("cards", JSONArray(cards.values.map {
        JSONObject().put("id", it.id).put("title", it.title).put("category", it.category)
            .put("created_at", it.createdAt).put("text", it.text.take(600)).put("truncated", it.text.length > 600)
            .put("sources", JSONArray(it.memorySources))
    })).put("topics", JSONArray(topics))
    val integer = JSONObject().put("type", "integer")
    val arguments = JsonSchema.obj("id" to JsonSchema.string(), "offset" to integer, required = listOf("id"))
    return DailyReviewMaterial(overview, mapOf(
        "read_day_topic" to ToolDefinition(arguments) { args ->
            val id = args.getString("id")
            require(id in topicIds) { "只能读取当天概览中的主题" }
            SessionStore.locked(context) { db -> MemoryTopicTools.read(db, id, args.optInt("offset", 0), 20) }
        },
        "read_day_card" to ToolDefinition(arguments) { args ->
            val card = requireNotNull(cards[args.getString("id")]) { "只能读取当天概览中的回忆" }
            val offset = args.optInt("offset", 0)
            require(offset in 0..card.text.length)
            val end = minOf(card.text.length.toLong(), offset.toLong() + 12000).toInt()
            JSONObject().put("id", card.id).put("text", card.text.substring(offset, end))
                .put("sources", JSONArray(card.memorySources)).put("has_more", end < card.text.length).put("next_offset", end)
        },
    ))
}
