package com.locusable.admh.speech

internal class VocabularyCorrection(words: List<String>, private val sound: (Char) -> String) {
    private val entries = words.distinct().groupBy { word -> word.map(sound) }
    private val lengths = entries.keys.map { it.size }.distinct().sortedDescending()

    fun correct(text: String): String {
        if (entries.isEmpty()) return text
        val sounds = text.map(sound)
        val result = StringBuilder(text.length)
        var position = 0
        while (position < text.length) {
            var consumed = 0
            for (length in lengths) {
                if (position + length > text.length) continue
                val candidates = entries[sounds.subList(position, position + length)] ?: continue
                val original = text.substring(position, position + length)
                fun latinWord(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c.isDigit() || c == '_'
                if ((latinWord(original.first()) && position > 0 && latinWord(text[position - 1])) ||
                    (latinWord(original.last()) && position + length < text.length && latinWord(text[position + length]))) continue
                result.append(if (original in candidates || candidates.size != 1) original else candidates.single())
                consumed = length
                break
            }
            if (consumed == 0) { result.append(text[position]); consumed = 1 }
            position += consumed
        }
        return result.toString()
    }

    fun correct(transcript: TimedTranscript): TimedTranscript {
        val corrected = correct(transcript.text)
        if (corrected == transcript.text) return transcript
        fun replace(parts: List<TimedText>): List<TimedText> {
            if (parts.joinToString("") { it.text } != transcript.text) return parts
            var position = 0
            return parts.map { part ->
                part.copy(text = corrected.substring(position, position + part.text.length)).also { position += part.text.length }
            }
        }
        val words = replace(transcript.words)
        val parts = if (words.joinToString("") { it.text } == corrected) timedSentences(words) else replace(transcript.parts)
        return transcript.copy(text = corrected, parts = parts, words = words)
    }
}
