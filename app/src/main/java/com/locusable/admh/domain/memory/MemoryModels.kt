package com.locusable.admh.domain.memory

import com.locusable.admh.domain.text.hasTranscriptContent
import org.json.JSONObject

internal data class MemorySegment(val id: String, val sessionId: String, val startedAt: Long, val endedAt: Long, val text: String, val speaker: com.locusable.admh.speaker.SpeakerMatch = com.locusable.admh.speaker.SpeakerMatch(), val speakerName: String? = null, val speakerIsSelf: Boolean = false,
    val audioTags: AudioTags? = null) {
    fun json(full: Boolean = true) = JSONObject().put("id", id).put("session_id", sessionId).put("started_at", startedAt)
        .put("speaker", speaker.json().put("name", speakerName ?: JSONObject.NULL).put("is_self", speakerIsSelf)).put("ended_at", endedAt).put("text", if (full) text else text.take(500)).put("truncated", !full && text.length > 500)
        .put("audio_tags", audioTags?.json())
}
internal data class SummaryBatch(val id: String, val ids: List<String>, val input: String, val createdAt: Long)
internal data class SummaryStatus(val pending: Boolean = false, val error: String = "")

internal const val SUMMARY_BATCH_MAX_ROWS = 250
internal const val SUMMARY_BATCH_MAX_CHARACTERS = 32_000
internal const val MEMORY_BATCHES_PER_RUN = 64
internal const val MEMORY_REQUESTS_PER_BATCH = 3
internal const val TOPIC_SILENCE_MILLIS = 15 * 60_000L
internal data class MemoryTopic(val id: String, val title: String, val summary: String, val startedAt: Long, val endedAt: Long, val revision: Int, val closed: Boolean = false, val provisionalTitle: String = "") { val displayTitle: String get() = title.ifBlank { provisionalTitle } }
internal data class MemoryTimelineEntry(val id: String, val startedAt: Long, val memory: MemorySegment? = null, val topic: MemoryTopic? = null, val hiddenByShortFilter: Boolean = false, val transcriptParts: List<MemorySegment> = emptyList(), val hasContent: Boolean = true)
internal data class TopicBatch(val memories: List<MemorySegment>, val previous: MemoryTopic?, val context: List<MemorySegment>,
    val interveningContext: List<MemorySegment> = emptyList(), val interveningComplete: Boolean = true,
    val endsAtSilence: Boolean = false, val startsAfterSilence: Boolean = false,
    val canDeferTail: Boolean = false, val overflow: MemorySegment? = null)
internal data class TopicDraft(val sources: List<String>, val continues: Boolean, val provisionalTitle: String = "")

internal data class TopicPartition(val topics: List<TopicDraft>, val pendingFrom: String?)

private val topicSentenceBoundary = Regex("""[。！？!?…\r\n]+|\.(?=\s|$)""")

internal fun Iterable<MemorySegment>.hasMinimumTopicEvidence(): Boolean = asSequence()
    .flatMap { topicSentenceBoundary.splitToSequence(it.text) }
    .filter(::hasTranscriptContent)
    .take(3).count() == 3

internal fun TopicBatch.deferredTailStart(drafts: List<TopicDraft>, pendingFrom: String?): Int {
    if (pendingFrom == null) return memories.size
    require(!endsAtSilence && (canDeferTail || overflow != null)) { "Batch cannot defer sources" }
    val start = memories.indexOfFirst { it.id == pendingFrom }
    val lastGrouped = drafts.lastOrNull()?.sources?.lastOrNull()
    require(start >= 0 && (lastGrouped == null || start > memories.indexOfLast { it.id == lastGrouped })) {
        "pending_from must identify an ungrouped suffix after all topics"
    }
    return start
}

internal fun validateTopicDrafts(batch: TopicBatch, drafts: List<TopicDraft>) {
    require(drafts.size <= batch.memories.size) { "Too many topics" }
    val positions = batch.memories.mapIndexed { index, row -> row.id to index }.toMap()
    val selected = drafts.flatMap { it.sources }.map { requireNotNull(positions[it]) { "Unknown source" } }
    require(selected.zipWithNext().all { (a, b) -> a < b }) { "Sources must be unique and chronological" }
    drafts.forEachIndexed { index, draft ->
        require(draft.sources.isNotEmpty()) { "Empty topic sources" }
        require(draft.provisionalTitle.length <= 100) { "Topic title too long" }
        val rows = draft.sources.map { id -> batch.memories.first { it.id == id } }
        require(draft.continues || rows.hasMinimumTopicEvidence()) { "A standalone exchange cannot form a topic" }
        val zone = java.time.ZoneId.systemDefault()
        val day = java.time.Instant.ofEpochMilli(rows.first().startedAt).atZone(zone).toLocalDate()
        require(rows.all { java.time.Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate() == day }) {
            "A topic cannot cross calendar days"
        }
        require(!draft.continues || (index == 0 && batch.previous != null && !batch.previous.closed &&
            batch.memories.first().startedAt >= (batch.context.maxOfOrNull { it.startedAt } ?: batch.previous.endedAt) &&
            java.time.Instant.ofEpochMilli(batch.memories.first().startedAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate() ==
                java.time.Instant.ofEpochMilli(batch.previous.startedAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate())) { "Invalid previous topic continuation" }
        var coveredThrough = if (draft.continues) checkNotNull(batch.previous).endedAt else rows.first().endedAt
        for (row in rows) {
            require(row.startedAt - coveredThrough < TOPIC_SILENCE_MILLIS) {
                "Source ${row.id} starts after 15 minutes without dialogue in this topic; split the topic at that gap."
            }
            coveredThrough = maxOf(coveredThrough, row.endedAt)
        }
    }
}
