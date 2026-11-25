package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.DailyMemoryBatch
import org.json.JSONArray
import org.json.JSONObject

internal suspend fun dailyReviewOverview(context: Context, batch: DailyMemoryBatch): JSONObject {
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
    return JSONObject().put("cards", JSONArray(cards.values.map {
        JSONObject().put("id", it.id).put("title", it.title).put("category", it.category)
            .put("created_at", it.createdAt).put("text", it.text.take(600)).put("truncated", it.text.length > 600)
            .put("sources", JSONArray(it.memorySources))
    })).put("topics", JSONArray(topics))
}
