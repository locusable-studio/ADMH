package com.locusable.admh.capture

import com.locusable.admh.application.memory.drainMemoryBatches
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MemoryExtractionBatchTest {
    @Test fun cappedExtractionReportsRemainingWorkForAContinuation() = runBlocking {
        var batches = 0
        assertFalse(drainMemoryBatches(maxBatches = 2) { batches++; false })
        assertEquals(2, batches)
        assertTrue(drainMemoryBatches(maxBatches = 2) { batches++; true })
        assertEquals(3, batches)
    }

    @Test fun extractionFailurePropagatesInsteadOfClaimingSuccessfulDrain() = runBlocking {
        var batches = 0
        try {
            drainMemoryBatches(maxBatches = 3) {
                batches++
                throw java.io.IOException("temporary network failure")
            }
            fail("Expected retryable failure")
        } catch (_: java.io.IOException) { }
        assertEquals(1, batches)
    }
}
