package com.locusable.admh.domain.memory

import kotlin.math.sqrt

internal object MemoryTranscriptQuality {
    fun audible(samples: FloatArray, start: Int, end: Int): Boolean {
        require(start >= 0 && end >= start && end <= samples.size)
        if (end - start < 1280) return false
        var power = 0.0
        for (index in start until end) {
            val sample = samples[index]
            if (!sample.isFinite()) return false
            power += sample.toDouble() * sample
        }
        return sqrt(power / (end - start)) >= 0.0025
    }
}
