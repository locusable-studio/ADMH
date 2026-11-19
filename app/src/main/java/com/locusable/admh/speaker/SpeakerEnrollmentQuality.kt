package com.locusable.admh.speaker

internal const val ENROLLMENT_MIN_SIMILARITY = 0.60f

internal fun hasEnoughEnrollmentSpeech(sampleCount: Int) = sampleCount >= 12 * 16_000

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
