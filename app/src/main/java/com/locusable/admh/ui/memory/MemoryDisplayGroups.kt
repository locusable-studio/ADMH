package com.locusable.admh.ui.memory

import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.MemoryTimelineEntry

import com.locusable.admh.capture.*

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
    memoryTranscriptGroups(rows).map { ordered ->
        val key = ordered.first().displayKey()
        ordered.first().copy(
            id = "display-${key.chunk}-${key.start}-${key.end}-${key.speaker}-${key.status}",
            text = ordered.joinToString("\n\n") { it.text })
    }

internal fun groupMemoryTimeline(rows: List<MemoryTimelineEntry>): List<MemoryTimelineEntry> {
    val shown = mutableSetOf<MemoryDisplayKey>()
    val originals = rows.mapNotNull { it.memory }.groupBy { it.displayKey() }
    return buildList {
        rows.forEach { entry ->
            val memory = entry.memory
            if (memory == null) add(entry)
            else if (shown.add(memory.displayKey())) {
                val key = memory.displayKey()
                val parts = checkNotNull(originals[key])
                val merged = groupMemoryTranscripts(parts).single()
                add(entry.copy(id = merged.id, memory = merged, transcriptParts = memoryTranscriptGroups(parts).single()))
            }
        }
    }
}
