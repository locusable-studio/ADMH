package com.locusable.admh.domain.memory

import com.locusable.admh.domain.text.hasTranscriptContent
import org.json.JSONObject

internal data class MemorySegment(val id: String, val sessionId: String, val startedAt: Long, val endedAt: Long, val text: String, val speaker: com.locusable.admh.speaker.SpeakerMatch = com.locusable.admh.speaker.SpeakerMatch(), val speakerName: String? = null, val speakerIsSelf: Boolean = false,
    val audioTags: AudioTags? = null) {
    fun isOwnSpeech() = speaker.status == "matched" && speakerIsSelf

    val hasConfirmedSelfSpeech get() = isOwnSpeech() && speaker.hasFullSelfCoverage

    fun json(full: Boolean = true) = JSONObject().put("id", id).put("session_id", sessionId).put("started_at", startedAt)
        .put("speaker", speaker.json().put("name", speakerName ?: JSONObject.NULL).put("is_self", speakerIsSelf)).put("ended_at", endedAt).put("text", if (full) text else text.take(500)).put("truncated", !full && text.length > 500)
        .put("audio_tags", audioTags?.json())
}
internal data class SummaryBatch(val id: String, val ids: List<String>, val input: String, val createdAt: Long) {
    val checkpointKey get() = "cards-v4:$id"
}
internal data class SummaryStatus(val pending: Boolean = false, val error: String = "")

internal const val SUMMARY_BATCH_MAX_ROWS = 250
internal const val SUMMARY_BATCH_MAX_CHARACTERS = 32_000
internal const val MEMORY_BATCHES_PER_RUN = 64
internal const val MEMORY_REQUESTS_PER_BATCH = 3
internal const val TOPIC_SILENCE_MILLIS = 15 * 60_000L
internal data class MemoryTopic(val id: String, val title: String, val summary: String, val startedAt: Long, val endedAt: Long,
    val revision: Int, val closed: Boolean = false, val provisionalTitle: String = "", val clipped: Boolean = false) {
    val displayTitle: String get() = if (clipped) "" else title.ifBlank { provisionalTitle }
    val displaySummary: String get() = if (clipped) "" else summary
    val needsReview: Boolean get() = !closed || summary.isBlank()
}
internal data class MemoryTimelineEntry(val id: String, val startedAt: Long, val memory: MemorySegment? = null, val topic: MemoryTopic? = null, val hiddenByShortFilter: Boolean = false, val transcriptParts: List<MemorySegment> = emptyList(), val hasContent: Boolean = true,
    val hasSelfParticipation: Boolean = false)
internal const val TOPIC_CONTINUATION_LIMIT = 3
internal data class TopicContinuation(val topic: MemoryTopic, val evidence: List<MemorySegment>)
internal data class TopicBatch(val memories: List<MemorySegment>, val recentTopics: List<TopicContinuation> = emptyList(),
    val interveningContext: List<MemorySegment> = emptyList(), val interveningComplete: Boolean = true,
    val endsAtSilence: Boolean = false, val startsAfterSilence: Boolean = false,
    val canDeferTail: Boolean = false, val overflow: MemorySegment? = null)
internal data class TopicDraft(val sources: List<String>, val continuationId: String? = null, val provisionalTitle: String = "")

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
    val grouped = drafts.flatMap { it.sources }.toSet()
    require(start >= 0 && start > memories.indexOfLast { it.id in grouped }) {
        "pending_from must identify an ungrouped suffix after all topics"
    }
    return start
}

internal fun validateTopicDrafts(batch: TopicBatch, drafts: List<TopicDraft>) {
    require(drafts.size <= batch.memories.size) { "Too many topics" }
    val positions = batch.memories.mapIndexed { index, row -> row.id to index }.toMap()
    val candidates = batch.recentTopics.associateBy { it.topic.id }
    val selected = mutableSetOf<String>()
    val continued = mutableSetOf<String>()
    val zone = java.time.ZoneId.systemDefault()
    var previousGroupStart = -1
    for (draft in drafts) {
        require(draft.sources.isNotEmpty()) { "Empty topic sources" }
        require(draft.provisionalTitle.length <= 100) { "Topic title too long" }
        val indices = draft.sources.map { requireNotNull(positions[it]) { "Unknown source" } }
        require(indices.first() > previousGroupStart && indices.zipWithNext().all { (a, b) -> a < b } &&
            draft.sources.all(selected::add)) { "Sources must be unique and chronological" }
        previousGroupStart = indices.first()
        val rows = indices.map(batch.memories::get)
        val day = MemoryDay(java.time.Instant.ofEpochMilli(rows.first().startedAt).atZone(zone).toLocalDate(), zone)
        require(rows.all { day.contains(it.startedAt) }) { "A topic cannot cross calendar days" }
        val prior = draft.continuationId?.let { id ->
            val candidate = candidates[id]
            require(candidate != null && continued.add(id) && !candidate.topic.closed && !batch.startsAfterSilence &&
                day.contains(candidate.topic.startedAt) &&
                rows.first().startedAt >= (candidate.evidence.lastOrNull()?.startedAt ?: candidate.topic.endedAt)) {
                "Invalid previous topic continuation"
            }
            candidate.topic
        }
        require(prior != null || rows.hasMinimumTopicEvidence()) { "A standalone exchange cannot form a topic" }
        var coveredThrough = prior?.endedAt ?: rows.first().endedAt
        for (row in rows) {
            require(row.startedAt - coveredThrough < TOPIC_SILENCE_MILLIS) {
                "Source ${row.id} starts after 15 minutes without dialogue in this topic; split the topic at that gap."
            }
            coveredThrough = maxOf(coveredThrough, row.endedAt)
        }
    }
}
