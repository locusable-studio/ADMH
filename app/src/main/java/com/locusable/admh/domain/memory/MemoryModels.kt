package com.locusable.admh.domain.memory

import org.json.JSONObject

internal data class MemorySegment(val id: String, val sessionId: String, val startedAt: Long, val endedAt: Long, val text: String, val speaker: com.locusable.admh.speaker.SpeakerMatch = com.locusable.admh.speaker.SpeakerMatch(), val speakerName: String? = null, val speakerIsSelf: Boolean = false) {
    fun json(full: Boolean = true) = JSONObject().put("id", id).put("session_id", sessionId).put("started_at", startedAt)
        .put("speaker", speaker.json().put("name", speakerName ?: JSONObject.NULL).put("is_self", speakerIsSelf)).put("ended_at", endedAt).put("text", if (full) text else text.take(500)).put("truncated", !full && text.length > 500)
}
internal data class SummaryBatch(val id: String, val ids: List<String>, val input: String, val createdAt: Long)
internal data class SummaryStatus(val pending: Boolean = false, val error: String = "")

internal const val TOPIC_GAP_MILLIS = 5 * 60_000L
internal const val TOPIC_BATCH_SIZE = 50
internal data class MemoryTopic(val id: String, val title: String, val summary: String, val startedAt: Long, val endedAt: Long, val revision: Int, val closed: Boolean = false)
internal data class MemoryTimelineEntry(val id: String, val startedAt: Long, val memory: MemorySegment? = null, val topic: MemoryTopic? = null, val hiddenByShortFilter: Boolean = false, val transcriptParts: List<MemorySegment> = emptyList())
internal data class TopicBatch(val memories: List<MemorySegment>, val previous: MemoryTopic?, val context: List<MemorySegment>)
internal data class TopicDraft(val sources: List<String>, val continues: Boolean, val standalone: Boolean = false)

internal fun validateTopicDrafts(batch: TopicBatch, drafts: List<TopicDraft>) {
    require(drafts.isNotEmpty() && drafts.size <= batch.memories.size)
    require(drafts.flatMap { it.sources } == batch.memories.map { it.id }) { "Sources must partition the input in chronological order" }
    drafts.forEachIndexed { index, draft ->
        require(draft.sources.isNotEmpty())
        val rows = draft.sources.map { id -> batch.memories.first { it.id == id } }
        require(!draft.standalone || !draft.continues) { "Standalone memories cannot continue a topic" }
        if (draft.standalone) return@forEachIndexed
        var end = rows.first().endedAt
        rows.drop(1).forEach {
            require(it.startedAt - end < TOPIC_GAP_MILLIS) { "A topic cannot cross a gap of five minutes" }
            end = maxOf(end, it.endedAt)
        }
        require(!draft.continues || (index == 0 && batch.previous != null && !batch.previous.closed &&
            batch.memories.first().startedAt >= (batch.context.maxOfOrNull { it.startedAt } ?: batch.previous.endedAt) &&
            batch.memories.first().startedAt - batch.previous.endedAt < TOPIC_GAP_MILLIS &&
            java.time.Instant.ofEpochMilli(batch.memories.first().startedAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate() ==
                java.time.Instant.ofEpochMilli(batch.previous.startedAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate()))
    }
}
