package com.locusable.admh.domain.memory

internal object MemoryTextSegments {
    fun join(previous: String, next: String): String {
        if (previous.isBlank()) return next
        if (next.isBlank()) return previous
        val separator = if (previous.last().code < 128 && next.first().code < 128) " " else ""
        return previous + separator + next
    }

    fun split(text: String): List<String> {
        val result = mutableListOf<String>()
        val part = StringBuilder()
        var quoteDepth = 0
        var sentenceEnded = false
        val content = text.trim()
        content.forEachIndexed { index, character ->
            part.append(character)
            when (character) {
                '“', '‘', '「', '『' -> quoteDepth++
                '”', '’', '」', '』' -> quoteDepth = maxOf(0, quoteDepth - 1)
            }
            val next = content.getOrNull(index + 1)
            val end = character in "。！？!?" ||
                (character == '.' && (next == null || next.isWhitespace())) || character == '\n'
            sentenceEnded = if (end) true else if (character in "”’」』") sentenceEnded else false
            if (sentenceEnded && quoteDepth == 0 && (next == null || next !in "。！？!?”’」』")) {
                part.toString().trim().takeIf { it.isNotEmpty() }?.let(result::add)
                part.clear()
            }
        }
        part.toString().trim().takeIf { it.isNotEmpty() }?.let(result::add)
        return result
    }
}
