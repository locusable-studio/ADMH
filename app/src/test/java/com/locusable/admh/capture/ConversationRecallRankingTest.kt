package com.locusable.admh.capture

import com.locusable.admh.application.conversation.rankConversationMatches
import org.junit.Assert.*
import org.junit.Test

class ConversationRecallRankingTest {
    @Test fun semanticMatchesCanRecallDifferentWording() {
        assertEquals(listOf(7L), rankConversationMatches(emptyList(), listOf(7L to 0.82)))
    }
    @Test fun sharedMatchesRankFirstWithoutDuplicates() {
        assertEquals(listOf(2L, 1L, 3L), rankConversationMatches(
            listOf(1L to 1001.0, 2L to 2.0), listOf(2L to 0.9, 3L to 0.8)))
    }
    @Test fun missingVectorsKeepKeywordSearchAndStableTieOrder() {
        assertEquals(listOf(8L, 3L), rankConversationMatches(listOf(3L to 2.0, 8L to 2.0), emptyList()))
        assertTrue(rankConversationMatches(emptyList(), emptyList()).isEmpty())
    }
}
