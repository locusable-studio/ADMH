package com.locusable.admh.speech

import com.locusable.admh.data.memory.entityBoundary
import com.locusable.admh.data.memory.entityOffsets
import com.locusable.admh.data.memory.entityText

internal class VocabularyCorrection(words: List<String>, private val sound: (Char) -> String) {
    private class Node {
        val next = mutableMapOf<String, Node>()
        var name: String? = null
        var ambiguous = false
    }

    private val root = Node()

    init {
        for (word in words) {
            val name = entityText(word)
            if (name.length < 2) continue
            var node = root
            for (c in name) node = node.next.getOrPut(sound(c)) { Node() }
            if (node.name != null && node.name != name) node.ambiguous = true
            node.name = name
        }
    }

    fun correct(text: String): String {
        if (root.next.isEmpty()) return text
        val source = entityText(text)
        val offsets = entityOffsets(text, source)
        val sounds = source.map(sound)
        val result = StringBuilder(text)
        var start = 0
        while (start < source.length) {
            var node = root
            var match: Node? = null
            for (i in start until source.length) {
                node = node.next[sounds[i]] ?: break
                val name = node.name ?: continue
                if (entityBoundary(source, name, start)) match = node
            }
            val name = match?.name
            if (name == null) {
                start++
                continue
            }
            // An ambiguous longer name also protects its shorter prefixes from replacement.
            if (!match.ambiguous) for (i in name.indices) {
                result.setCharAt(offsets?.get(start + i) ?: (start + i), name[i])
            }
            start += name.length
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
