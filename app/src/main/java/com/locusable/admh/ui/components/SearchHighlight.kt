package com.locusable.admh.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight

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

@Composable
internal fun searchHighlight(text: String): AnnotatedString {
    val query = LocalSearchQuery.current
    val terms = LocalHighlightVocabulary.current
    if (text.isEmpty() || (query.isBlank() && terms.isEmpty())) return AnnotatedString(text)
    val ranges = literalMatchRanges(text, query)
    val darkTheme = highlightDarkTheme()
    val highlight = SpanStyle(background = MaterialTheme.colorScheme.tertiaryContainer,
        color = MaterialTheme.colorScheme.onTertiaryContainer, fontWeight = FontWeight.SemiBold)
    return buildAnnotatedString {
        append(text)
        ranges.forEach { addStyle(highlight, it.first, it.last + 1) }
        addVocabularyHighlights(text, terms, darkTheme)
    }
}
