package com.locusable.admh.speaker

internal fun recognitionWindows(samples: FloatArray): List<FloatArray> {
    if (samples.size < 4000) return emptyList()
    val size = minOf(samples.size, 4 * 16000)
    val count = if (samples.size <= size) 1 else 2
    return (0 until count).map { index ->
        val start = if (count == 1) 0 else (samples.size - size) * index / (count - 1)
        samples.copyOfRange(start, start + size)
    }
}

internal fun meanSpeakerEmbedding(vectors: List<FloatArray>): FloatArray? {
    if (vectors.isEmpty()) return null
    val normalized = vectors.map { SpeakerMath.normalize(it) ?: return null }
    val size = normalized.first().size
    if (normalized.any { it.size != size }) return null
    return SpeakerMath.normalize(FloatArray(size) { index -> normalized.sumOf { it[index].toDouble() }.toFloat() / normalized.size })
}
