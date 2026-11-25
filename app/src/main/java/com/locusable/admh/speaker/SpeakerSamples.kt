package com.locusable.admh.speaker

internal fun speakerSamples(samples: FloatArray, intervals: List<SpeakerInterval>): Map<Int, FloatArray> =
    intervals.filter { it.speaker != null }.groupBy { checkNotNull(it.speaker) }.mapValues { (_, parts) ->
        val output = FloatArray(parts.sumOf { it.end - it.start })
        var offset = 0
        parts.forEach {
            require(it.start >= 0 && it.end >= it.start && it.end <= samples.size)
            samples.copyInto(output, offset, it.start, it.end)
            offset += it.end - it.start
        }
        output
    }
