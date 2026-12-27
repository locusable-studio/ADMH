package com.locusable.admh.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import com.locusable.admh.data.memory.entityOffsets
import com.locusable.admh.data.memory.entityText

internal val LocalSearchQuery = compositionLocalOf { "" }

internal fun literalMatchRanges(text: String, query: String): List<IntRange> {
    val term = query.trim()
    if (term.isEmpty()) return emptyList()
    val ranges = mutableListOf<IntRange>()
    var start = text.indexOf(term, ignoreCase = true)
    while (start >= 0) {
        ranges += start until start + term.length
        start = text.indexOf(term, start + term.length, ignoreCase = true)
    }
    return ranges
}

internal fun transcriptMatchRanges(text: String, query: String): List<IntRange> {
    val normalized = entityText(text)
    val matches = literalMatchRanges(normalized,entityText(query))
    val offsets = entityOffsets(text,normalized) ?: return matches
    return matches.map { offsets[it.first]..offsets[it.last] }
}

@Composable
internal fun searchHighlight(text: String, transcript: Boolean = false): AnnotatedString {
    val query = LocalSearchQuery.current
    val terms = LocalHighlightVocabulary.current
    if (text.isEmpty() || (query.isBlank() && terms.isEmpty())) return AnnotatedString(text)
    val ranges = if (transcript && query.isNotBlank()) transcriptMatchRanges(text,query) else literalMatchRanges(text, query)
    val darkTheme = highlightDarkTheme()
    val colors = MaterialTheme.colorScheme
    val highlight = SpanStyle(background = colors.tertiaryContainer.copy(alpha = .78f),
        color = colors.onTertiaryContainer, fontWeight = FontWeight.SemiBold)
    return buildAnnotatedString {
        append(text)
        ranges.forEach { addStyle(highlight, it.first, it.last + 1) }
        addVocabularyHighlights(text, terms, darkTheme)
    }
}
