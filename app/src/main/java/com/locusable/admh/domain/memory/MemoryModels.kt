package com.locusable.admh.domain.memory

import com.locusable.admh.domain.text.isLowInformationTranscript
import org.json.JSONObject

internal data class MemorySegment(val id: String, val sessionId: String, val startedAt: Long, val endedAt: Long, val text: String, val speaker: com.locusable.admh.speaker.SpeakerMatch = com.locusable.admh.speaker.SpeakerMatch(), val speakerName: String? = null, val speakerIsSelf: Boolean = false,
    val audioTags: AudioTags? = null, val lowInfo: Boolean = false) {
    // Older journal links can have cleared the stored flag. Apply the transcript view's rule as well.
    val eligibleForAi get() = !lowInfo && !isLowInformationTranscript(text)

    fun json(full: Boolean = true) = JSONObject().put("id", id).put("session_id", sessionId).put("started_at", startedAt)
        .put("speaker", speaker.json().put("name", speakerName ?: JSONObject.NULL).put("is_self", speakerIsSelf)).put("ended_at", endedAt).put("text", if (full) text else text.take(500)).put("truncated", !full && text.length > 500)
        .put("audio_tags", audioTags?.json())
}
internal const val MEMORY_BATCHES_PER_RUN = 64
