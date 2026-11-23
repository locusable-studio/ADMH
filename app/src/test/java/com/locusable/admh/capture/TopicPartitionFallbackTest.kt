package com.locusable.admh.capture

import com.locusable.admh.ai.AiHttpException
import com.locusable.admh.ai.RequestContextLimitException
import com.locusable.admh.application.memory.partitionWithContextFallback
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.TopicBatch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class TopicPartitionFallbackTest {
    @Test fun contextRejectionsRetryWithSmallerChronologicalPrefixes() = runBlocking {
        val rows = (0L until 8L).map { MemorySegment("source-$it", "session", it, it + 1, "dialogue") }
        val batch = TopicBatch(rows, null, emptyList(), endsAtSilence = true, startsAfterSilence = true)
        val attempts = mutableListOf<Int>()

        val result = partitionWithContextFallback(batch) { candidate ->
            attempts += candidate.memories.size
            when (candidate.memories.size) {
                8 -> throw AiHttpException(400, "too long", "context_length_exceeded")
                4 -> throw RequestContextLimitException()
                else -> candidate
            }
        }

        assertEquals(listOf(8, 4, 2), attempts)
        assertEquals(rows.take(2), result.memories)
        assertEquals(batch.startsAfterSilence, result.startsAfterSilence)
        assertFalse(result.endsAtSilence)
        assertFalse(result.canDeferTail)
        assertNull(result.overflow)
    }
}
