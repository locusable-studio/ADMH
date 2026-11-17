package com.locusable.admh.capture

import com.locusable.admh.ui.components.literalMatchRanges
import org.junit.Assert.*
import org.junit.Test

class SearchHighlightTest {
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
