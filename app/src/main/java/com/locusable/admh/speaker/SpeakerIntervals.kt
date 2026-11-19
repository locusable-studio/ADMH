package com.locusable.admh.speaker

internal data class SpeakerTurn(val start: Float, val end: Float, val speaker: Int)
internal data class SpeakerInterval(val start: Int, val end: Int, val speaker: Int?, val overlap: Boolean = false)

internal fun speakerIntervals(turns: List<SpeakerTurn>, sampleCount: Int): List<SpeakerInterval> {
    require(sampleCount >= 0)
    val ranges = turns.filter { it.start.isFinite() && it.end.isFinite() }.mapNotNull {
        val start = (it.start * 16_000).toInt().coerceIn(0, sampleCount)
        val end = (it.end * 16_000).toInt().coerceIn(0, sampleCount)
        if (end > start) SpeakerInterval(start, end, it.speaker) else null
    }
    val boundaries = (listOf(0, sampleCount) + ranges.flatMap { listOf(it.start, it.end) }).distinct().sorted()
    val result = mutableListOf<SpeakerInterval>()
    boundaries.zipWithNext().forEach { (start, end) ->
        val speakers = ranges.filter { it.start < end && it.end > start }.map { it.speaker }.distinct()
        val speaker = speakers.singleOrNull()
        val overlap = speakers.size > 1
        val last = result.lastOrNull()
        if (last != null && last.speaker == speaker && last.overlap == overlap && last.end == start)
            result[result.lastIndex] = last.copy(end = end)
        else result.add(SpeakerInterval(start, end, speaker, overlap))
    }
    return result
}

internal fun transcriptionIntervals(
    intervals: List<SpeakerInterval>, turns: List<SpeakerTurn>, maxPauseSamples: Int = 4800,
): List<SpeakerInterval> {
    val result = mutableListOf<SpeakerInterval>()
    intervals.forEachIndexed { index, interval ->
        val previous = result.lastOrNull()
        val next = intervals.getOrNull(index + 1)
        val silent = interval.speaker == null && turns.none {
            it.start.isFinite() && it.end.isFinite() &&
                (it.start * 16000).toInt() < interval.end && (it.end * 16000).toInt() > interval.start
        }
        val speaker = if (silent && interval.end - interval.start <= maxPauseSamples &&
            previous?.speaker != null && previous.speaker == next?.speaker &&
            previous.end == interval.start && next.start == interval.end) previous.speaker else interval.speaker
        if (previous != null && previous.speaker == speaker && previous.overlap == interval.overlap && previous.end == interval.start)
            result[result.lastIndex] = previous.copy(end = interval.end)
        else result.add(interval.copy(speaker = speaker))
    }
    return result
}
