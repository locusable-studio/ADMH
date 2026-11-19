package com.locusable.admh.speaker

internal const val ENROLLMENT_MIN_SIMILARITY = 0.60f

internal fun enrollmentWindows(samples: FloatArray): List<FloatArray> {
    if (samples.size < 12 * 16_000) return emptyList()
    return (0 until 3).map { index ->
        samples.copyOfRange(samples.size * index / 3, samples.size * (index + 1) / 3)
    }
}

internal fun consistentEnrollment(vectors: List<FloatArray>): FloatArray? {
    if (vectors.size < 2) return null
    val normalized = vectors.map { SpeakerMath.normalize(it) ?: return null }
    val size = normalized.first().size
    if (normalized.any { it.size != size }) return null
    for (i in normalized.indices) for (j in 0 until i) {
        if (SpeakerMath.cosine(normalized[i], normalized[j]) < ENROLLMENT_MIN_SIMILARITY) return null
    }
    return SpeakerMath.normalize(FloatArray(size) { i -> normalized.sumOf { it[i].toDouble() }.toFloat() / normalized.size })
}
