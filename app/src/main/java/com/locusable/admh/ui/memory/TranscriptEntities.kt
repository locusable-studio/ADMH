package com.locusable.admh.ui.memory

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import com.locusable.admh.data.memory.JournalPage
import com.locusable.admh.data.memory.entityBoundary
import com.locusable.admh.data.memory.entityName
import com.locusable.admh.data.memory.entityText

internal data class TranscriptDisplay(
    val text: String,
    val links: List<AnnotatedString.Range<JournalPage>> = emptyList(),
) {
    fun linked(styled: AnnotatedString, nameStyle: SpanStyle, hintStyle: SpanStyle, go: (String) -> Unit): AnnotatedString {
        if (links.isEmpty()) return styled
        return buildAnnotatedString {
            var offset = 0
            for ((page, start, end) in links) {
                val linkStart = length + start - offset
                append(styled, offset, end)
                addStyle(nameStyle, linkStart, length)
                val spoken = entityText(text.substring(start, end))
                if (!spoken.equals(entityText(page.name), ignoreCase = true) &&
                    !text.startsWith("（${page.name}）", end) && !text.startsWith("(${page.name})", end)) {
                    val hintStart = length
                    append("（${page.name}）")
                    addStyle(hintStyle, hintStart, length)
                }
                addLink(LinkAnnotation.Clickable(page.id, TextLinkStyles()) { go("page/" + page.id) }, linkStart, length)
                offset = end
            }
            append(styled, offset, styled.length)
        }
    }
}

internal class TranscriptEntities(pages: List<JournalPage>) {
    private data class Name(val text: String, val page: JournalPage?)

    private val byInitial = buildMap<String, JournalPage?> {
        for (page in pages) for (value in page.aliases + page.name) {
            val key = entityName(value)?.lowercase() ?: continue
            if (key !in this) put(key, page) else if (get(key)?.id != page.id) put(key, null)
        }
    }.map { Name(it.key, it.value) }.sortedByDescending { it.text.length }.groupBy { it.text.first() }

    fun display(original: String, excluded: Set<String> = emptySet()): TranscriptDisplay {
        if (byInitial.isEmpty()) return TranscriptDisplay(original)
        val text = entityText(original)
        // ASR can insert spaces inside Chinese names. Link the original character range.
        var offset = 0
        val positions = if (text.length == original.length) null else IntArray(text.length) { index ->
            while (original[offset] != text[index]) offset++
            offset++
        }
        val links = buildList {
            var at = 0
            while (at < text.length) {
                val name = byInitial[text[at].lowercaseChar()]?.firstOrNull {
                    text.startsWith(it.text, at, ignoreCase = true) && entityBoundary(text, it.text, at)
                }
                if (name == null) {
                    at++
                    continue
                }
                val end = at + name.text.length
                if (name.page != null && name.page.id !in excluded) {
                    add(AnnotatedString.Range(name.page, positions?.get(at) ?: at, (positions?.get(end - 1) ?: (end - 1)) + 1))
                }
                at = end
            }
        }
        return TranscriptDisplay(original, links)
    }
}
