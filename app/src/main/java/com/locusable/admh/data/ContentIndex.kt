package com.locusable.admh.data

import java.util.Locale
import kotlin.math.sqrt

internal object ContentIndex {
    private val word = Regex("[\\p{L}\\p{N}]+")
    private val recallWord = Regex("[一-鿿]+|[\\p{L}\\p{N}&&[^一-鿿]]+")

    /** Query terms for interactive recall. Keep single Han characters only for explicit one-character searches. */
    class RecallQuery(names: List<String>) {
        private val phrases = names.map { it.trim().lowercase(Locale.ROOT) }.filter(String::isNotEmpty).distinct()
        private val terms = buildSet {
            for (phrase in phrases) for (match in recallWord.findAll(phrase)) {
                val token = match.value
                if (token.first() !in '一'..'鿿') add(token)
                else if (token.length > 1) {
                    add(token)
                    addAll(token.windowed(2))
                }
            }
        }

        private fun Char?.wordPart() = this != null && this !in '一'..'鿿' && isLetterOrDigit()

        private fun String.matchesTerm(term: String): Boolean {
            var start = indexOf(term)
            while (start >= 0) {
                if ((!term.first().wordPart() || !getOrNull(start - 1).wordPart()) &&
                    (!term.last().wordPart() || !getOrNull(start + term.length).wordPart())) return true
                start = indexOf(term,start + 1)
            }
            return false
        }

        fun score(content: String): Int {
            val text = content.lowercase(Locale.ROOT)
            if (phrases.any { text.matchesTerm(it) }) return Int.MAX_VALUE
            return terms.count { text.matchesTerm(it) }
        }
    }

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
