package com.locusable.admh.domain.memory

import org.json.JSONArray
import org.json.JSONObject

internal data class DailyMemorySummary(val day: MemoryDay, val cutoff: Long, val pending: Boolean, val result: JSONObject?, val error: String)
internal data class DailyMemoryBatch(val day: MemoryDay, val queueId: Long, val cutoff: Long, val maxRowId: Long,
    val revision: Int, val cursorAt: Long, val cursorId: String, val previous: JSONObject?, val rows: List<MemorySegment>, val last: Boolean,
    val overview: JSONObject = JSONObject())

internal sealed interface TopicReview {
    data object Dissolve : TopicReview
}

internal data class TopicText(val title: String, val summary: String) : TopicReview {
    fun validate() {
        require(title.isNotBlank() && title.length <= 100)
        require(summary.isNotBlank() && summary.length <= 2000)
    }
}
internal data class ClosedTopicBatch(val topic: MemoryTopic, val rows: List<MemorySegment>,
    val previous: TopicText?, val cursorAt: Long, val cursorId: String, val last: Boolean)

internal fun MemorySegment.topicSummarySource(topicStart: Long): JSONArray =
    JSONArray().put((startedAt - topicStart) / 1000)
        .put(speakerName?.takeIf { speaker.status == "matched" } ?: JSONObject.NULL)
        .put(text)
        .apply {
            audioTags?.let { put(it.emotion ?: JSONObject.NULL).put(it.event ?: JSONObject.NULL) }
        }
