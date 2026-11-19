package com.locusable.admh.capture

import androidx.compose.ui.text.buildAnnotatedString
import com.locusable.admh.ui.components.HighlightColor
import com.locusable.admh.ui.components.addVocabularyHighlights
import com.locusable.admh.ui.components.literalMatchRanges
import org.junit.Assert.*
import org.junit.Test

class SearchHighlightTest {
    @Test fun appliesEachVocabularyColorAtTheRenderedOffset() {
        val text = "SQL 修复 sql"
        val terms = mapOf("sql" to "BLUE", "修复" to "GREEN", "缺失" to "RED")
        val result = buildAnnotatedString {
            append("> ")
            val offset = length
            append(text)
            addVocabularyHighlights(text, terms, darkTheme = false, offset = offset)
        }
        assertEquals("> $text", result.text)
        val spans = result.spanStyles.sortedBy { it.start }
        assertEquals(listOf(2 to 5, 6 to 8, 9 to 12), spans.map { it.start to it.end })
        assertEquals(listOf(HighlightColor.BLUE, HighlightColor.GREEN, HighlightColor.BLUE).map { it.color(false) },
            spans.map { it.item.color })
    }

    @Test fun highlightsEveryLiteralMatchIgnoringCase() {
        assertEquals(listOf(0..2, 4..6), literalMatchRanges("SQL sql", "sql"))
        assertEquals(listOf(0..1, 3..4), literalMatchRanges("修复后修复", "修复"))
    }
    @Test fun punctuationIsLiteralAndWhitespaceOnlyDoesNotHighlight() {
        assertEquals(listOf(1..1), literalMatchRanges("a.b", "."))
        assertEquals(listOf(1..2), literalMatchRanges("a.*b", ".*"))
        assertTrue(literalMatchRanges("abc", "   ").isEmpty())
        assertTrue(literalMatchRanges("数据库修复", "修理").isEmpty())
    }
    @Test fun completePhraseIsNotSplitIntoWords() {
        assertTrue(literalMatchRanges("数据库稍后修复", "数据库 修复").isEmpty())
    }
}
