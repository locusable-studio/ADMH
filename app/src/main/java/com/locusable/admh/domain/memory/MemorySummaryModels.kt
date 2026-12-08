package com.locusable.admh.domain.memory

import org.json.JSONArray
import org.json.JSONObject

internal data class DailyMemorySummary(val day: MemoryDay, val cutoff: Long, val pending: Boolean, val result: JSONObject?, val error: String)
internal data class DailyMemoryBatch(val day: MemoryDay, val queueId: Long, val cutoff: Long, val maxRowId: Long,
    val revision: Int, val cursorAt: Long, val cursorId: String, val previous: JSONObject?, val rows: List<MemorySegment>, val last: Boolean,
    val overview: JSONObject = JSONObject())

internal sealed interface TopicReview {
    data object Dissolve : TopicReview
    data class Draft(val text: TopicText, val progress: List<TopicEvidence>) : TopicReview
}

internal data class TopicEvidence(val sourceId: String, val quote: String) {
    fun json() = JSONObject().put("source", sourceId).put("quote", quote)
}

internal data class TopicText(val title: String, val summary: String) : TopicReview {
    fun validate() {
        require(title.isNotBlank() && title.length <= 100)
        require(summary.isNotBlank() && summary.length <= 2000)
    }
}
internal data class ClosedTopicBatch(val topic: MemoryTopic, val rows: List<MemorySegment>,
    val previous: TopicText?, val cursorAt: Long, val cursorId: String, val last: Boolean,
    val priorProgress: List<TopicEvidence> = emptyList())

internal fun MemorySegment.topicSummarySource(topicStart: Long, label: String): JSONArray =
    JSONArray().put(label).put((startedAt - topicStart) / 1000)
        .put(speakerName?.takeIf { speaker.status == "matched" && (!speakerIsSelf || hasConfirmedSelfSpeech) } ?: JSONObject.NULL)
        .put(text)
        .put(hasConfirmedSelfSpeech)
        .apply {
            audioTags?.let { put(it.emotion ?: JSONObject.NULL).put(it.event ?: JSONObject.NULL) }
        }
