package com.locusable.admh.speaker

import kotlin.math.sqrt

internal object SpeakerMath {
    const val MATCH = 0.38f
    fun normalize(vector: FloatArray): FloatArray? {
        if (vector.isEmpty() || vector.any { !it.isFinite() }) return null
        val length = sqrt(vector.sumOf { it.toDouble() * it }.toFloat())
        if (!length.isFinite() || length < 1e-6f) return null
        return FloatArray(vector.size) { vector[it] / length }
    }
    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return -1f
        val x = normalize(a) ?: return -1f
        val y = normalize(b) ?: return -1f
        return x.indices.sumOf { (x[it] * y[it]).toDouble() }.toFloat().coerceIn(-1f, 1f)
    }
    fun match(vector: FloatArray?, self: SpeakerProfile): SpeakerMatch {
        if (vector == null || normalize(vector) == null) return SpeakerMatch(status = "unidentified")
        require(self.isSelf && self.id == SpeakerStore.SELF_ID)
        val score = cosine(vector, self.embedding)
        return if (score > MATCH) SpeakerMatch(self.id, "matched", score, isSelf = true)
        else SpeakerMatch(status = "other", score = score.coerceAtLeast(0f))
    }
}
