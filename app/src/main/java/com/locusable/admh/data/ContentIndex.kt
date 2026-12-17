package com.locusable.admh.data

import java.util.Locale
import kotlin.math.sqrt

internal object ContentIndex {
    private val word = Regex("[\\p{L}\\p{N}]+")

    fun terms(text: String): Set<String> = buildSet {
        word.findAll(text.lowercase(Locale.ROOT)).forEach { match ->
            add(match.value)
            if (match.value.any { it in '\u4e00'..'\u9fff' }) {
                addAll(match.value.windowed(2))
                match.value.filter { it in '\u4e00'..'\u9fff' }.forEach { add(it.toString()) }
            }
        }
    }

    internal fun cosine(a: FloatArray, b: FloatArray): Double {
        if (a.size != b.size || a.isEmpty()) return 0.0
        var dot = 0.0; var aa = 0.0; var bb = 0.0
        for (i in a.indices) { dot += a[i].toDouble() * b[i]; aa += a[i].toDouble() * a[i]; bb += b[i].toDouble() * b[i] }
        return if (aa > 0 && bb > 0) (dot / sqrt(aa * bb)).takeIf { it.isFinite() } ?: 0.0 else 0.0
    }
}
