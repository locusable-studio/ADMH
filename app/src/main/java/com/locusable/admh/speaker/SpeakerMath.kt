package com.locusable.admh.speaker

import kotlin.math.sqrt

internal object SpeakerMath {
    const val MATCH = 0.60f
    const val MARGIN = 0.10f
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
    fun match(vector: FloatArray?, profiles: List<SpeakerProfile>): SpeakerMatch {
        if (vector == null || normalize(vector) == null) return SpeakerMatch(status = "unidentified")
        val ranking = profiles.map { it.id to cosine(vector, it.embedding) }.sortedByDescending { it.second }
        val best = ranking.firstOrNull() ?: return SpeakerMatch(status = "other")
        return when {
            best.second < MATCH -> SpeakerMatch(status = "other", score = best.second.coerceAtLeast(0f))
            ranking.size > 1 && best.second - ranking[1].second < MARGIN -> SpeakerMatch(status = "unidentified", score = best.second)
            else -> SpeakerMatch(best.first, "matched", best.second)
        }
    }
    fun canJoin(a: SpeakerMatch, b: SpeakerMatch) =
        (a.status == "disabled" && b.status == "disabled") ||
            (a.status == "matched" && b.status == "matched" && a.id != null && a.id == b.id)
}
