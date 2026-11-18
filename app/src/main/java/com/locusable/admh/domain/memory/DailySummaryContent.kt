package com.locusable.admh.domain.memory

import org.json.JSONObject

internal data class DailySummaryHighlight(val text: String, val startedAt: Long, val endedAt: Long)

internal data class DailySummaryContent(
    val title: String, val body: String, val highlights: List<DailySummaryHighlight>, val encoded: String,
) {
    companion object {
        fun decode(encoded: String): DailySummaryContent {
            val value = JSONObject(encoded)
            val highlights = value.getJSONArray("highlights")
            return DailySummaryContent(value.getString("title"), value.getString("body"),
                (0 until highlights.length()).map { index ->
                    val item = highlights.getJSONObject(index)
                    DailySummaryHighlight(item.getString("text"), item.getLong("started_at"), item.getLong("ended_at"))
                }, encoded)
        }
    }
}
