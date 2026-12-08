package com.locusable.admh.domain.memory

import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.MemoryTimelineEntry


private data class MemoryDisplayKey(
    val session: String, val chunk: String, val start: Long, val end: Long,
    val speaker: String?, val status: String,
)

private fun MemorySegment.displayKey() = MemoryDisplayKey(
    sessionId, id.substringBefore(':'), startedAt, endedAt, speaker.id, speaker.status)

internal fun memoryTranscriptGroups(rows: List<MemorySegment>): List<List<MemorySegment>> =
    rows.groupBy { it.displayKey() }.values.map { parts ->
        parts.distinctBy { it.id }.sortedBy { it.id.substringAfter(':', "0").toIntOrNull() ?: 0 }
    }

internal fun groupMemoryTranscripts(rows: List<MemorySegment>): List<MemorySegment> =
    memoryTranscriptGroups(rows).map { it.mergeTranscript() }

private fun List<MemorySegment>.mergeTranscript(): MemorySegment {
    val key = first().displayKey()
    return first().copy(
        id = "display-${key.chunk}-${key.start}-${key.end}-${key.speaker}-${key.status}",
        text = joinToString("\n\n") { it.text },
    )
}

internal fun groupMemoryTimeline(rows: List<MemoryTimelineEntry>): List<MemoryTimelineEntry> {
    val shown = mutableSetOf<MemoryDisplayKey>()
    val originals = memoryTranscriptGroups(rows.mapNotNull { it.memory }).associateBy { it.first().displayKey() }
    return buildList {
        rows.forEach { entry ->
            val memory = entry.memory
            if (memory == null) add(entry)
            else {
                val key = memory.displayKey()
                if (shown.add(key)) {
                    val parts = originals.getValue(key)
                    val merged = parts.mergeTranscript()
                    add(entry.copy(id = merged.id, memory = merged, transcriptParts = parts))
                }
            }
        }
    }
}

internal fun <T> groupTranscriptTurns(rows: List<T>, segment: (T) -> MemorySegment?): List<List<T>> {
    val turns = mutableListOf<MutableList<T>>()
    var previous: MemorySegment? = null
    for (row in rows) {
        val current = segment(row)
        if (current != null && previous != null && current.continuesTurn(previous)) {
            turns.last().add(row)
        } else {
            turns.add(mutableListOf(row))
        }
        previous = current
    }
    return turns
}

private fun MemorySegment.continuesTurn(other: MemorySegment): Boolean {
    if (sessionId != other.sessionId || speaker.status != "matched" || other.speaker.status != "matched") return false
    val sameSpeaker = if (speakerIsSelf || other.speakerIsSelf) speakerIsSelf && other.speakerIsSelf
        else speaker.id != null && speaker.id == other.speaker.id
    val gap = if (startedAt < other.startedAt) other.startedAt - endedAt else startedAt - other.endedAt
    return sameSpeaker && gap <= 30_000L
}

/** Apply the same original-view filtering and turn grouping to rows in descending timeline order. */
internal fun visibleOriginalEntries(rows: List<MemoryTimelineEntry>, hideShort: Boolean, mergeTurns: Boolean): List<MemoryTimelineEntry> {
    val entries = groupMemoryTimeline(rows.filter { entry ->
        entry.hasContent && (mergeTurns || !hideShort || !entry.hiddenByShortFilter) &&
            (entry.memory?.let { com.locusable.admh.domain.text.hasTranscriptContent(it.text) } ?: true)
    })
    if (!mergeTurns) return entries
    return groupTranscriptTurns(entries) { it.memory }.mapNotNull { turn ->
        val visible = if (!hideShort) turn else turn.mapNotNull { entry ->
            val parts = entry.transcriptParts.filterNot { isSingleCharacterMemory(it.text) }
            entry.copy(transcriptParts = parts).takeIf { parts.isNotEmpty() || entry.topic != null }
        }
        visible.firstOrNull()?.let { newest ->
            newest.copy(transcriptParts = visible.asReversed().flatMap { it.transcriptParts })
        }
    }
}
