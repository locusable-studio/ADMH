package com.locusable.admh.capture

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AmbientChunkQueueTest {
    @Test fun deferredAndFailedItemsDoNotShortCircuitOtherSessions() = runBlocking {
        val visited = mutableListOf<String>()
        val failures = mutableListOf<String>()
        assertFalse(drainAmbientChunks(listOf("deferred", "broken", "independent"), process = {
            visited += it
            when (it) {
                "deferred" -> false
                "broken" -> throw IllegalArgumentException("temporary model error")
                else -> true
            }
        }, onFailure = { id, _ -> failures += id }))
        assertEquals(listOf("deferred", "broken", "independent"), visited)
        assertEquals(listOf("broken"), failures)
    }

    @Test fun sharedInferenceFailureDoesNotTurnIntoSuccessfulDrain() = runBlocking {
        val failures = mutableListOf<String>()
        assertFalse(drainAmbientChunks(listOf("a", "b"),
            process = { throw IllegalStateException("model unavailable") },
            onFailure = { id, _ -> failures += id }))
        assertEquals(listOf("a", "b"), failures)
        assertTrue(drainAmbientChunks(emptyList(), process = { error("empty") }))
    }

    @Test fun cancellationStopsImmediatelyWithoutReportingAChunkFailure() = runBlocking {
        val visited = mutableListOf<String>()
        try {
            drainAmbientChunks(listOf("cancel", "later"), process = {
                visited += it
                throw CancellationException("stop")
            }, onFailure = { _, _ -> fail("Cancellation is not a chunk failure") })
            fail("Expected cancellation")
        } catch (_: CancellationException) { }
        assertEquals(listOf("cancel"), visited)
    }

    @Test fun retriesAreBoundedIncludingPreviouslyScheduledCappedWork() {
        for (attempt in 0..2) assertTrue(shouldRetryAmbientTranscription(attempt, false))
        for (attempt in 3..10) assertFalse(shouldRetryAmbientTranscription(attempt, false))
        assertFalse(shouldRetryAmbientTranscription(0, true))
    }
}
