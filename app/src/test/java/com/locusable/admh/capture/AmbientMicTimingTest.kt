package com.locusable.admh.capture

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class AmbientMicTimingTest {
    @Test fun delayedInferenceDrainsBufferedSamplesAndReturnsToNormalCadence() = runBlocking {
        var now = 100L
        val starts = mutableListOf<Long>()
        val reads = mutableListOf<Long>()
        val done = IllegalStateException("finished")
        val result = runCatching {
            streamAmbientMic(AmbientMicSignal(), refresh = {}, read = {
                reads.add(now)
                if (reads.size == 6) throw done
                1600
            }, discardAfterGap = 1, onGap = {}, healthy = {}, consume = { _, start ->
                starts.add(start)
                if (reads.size == 1) now += 350
            }, clock = { now }, pause = { now += it })
        }
        assertEquals(done, result.exceptionOrNull())
        assertEquals(listOf(100L, 451L, 452L, 453L, 500L, 600L), reads)
        assertEquals(listOf(0L, 100L, 200L, 300L, 400L), starts)
    }

    @Test fun exactFrameCursorSurvivesPartialReadsAndWindowSplits() {
        val samples = AmbientSampleClock(1000, 16_000)
        var frames = 0L
        repeat(1500) {
            val size = if (it % 2 == 0) 1599 else 321
            val now = 1000 + (frames + size + 15) / 16 + 700
            assertEquals(1000 + frames / 16, samples.advance(now, size))
            frames += size
        }
        assertEquals(91_000L, samples.endMillis)
    }

    @Test fun emptyReadAndShortReadReanchorWithoutPollingInABusyLoop() = runBlocking {
        var now = 1000L
        val times = mutableListOf<Long>()
        val samples = AmbientSampleClock(now, 16_000)
        val done = IllegalStateException("finished")
        val result = runCatching {
            streamAmbientMic(AmbientMicSignal(), refresh = {}, read = {
                times.add(now)
                when (times.size) {
                    1 -> 0
                    2 -> 400.also { samples.alignToReadEnd(now, it) }
                    3 -> 1600
                    else -> throw done
                }
            }, discardAfterGap = 1, onGap = {}, healthy = {}, consume = { _, _ -> },
                clock = { now }, pause = { now += it }, timeline = samples)
        }
        assertEquals(done, result.exceptionOrNull())
        assertEquals(listOf(1000L, 1100L, 1200L, 1300L), times)
    }

    @Test fun gapAndDiscardStartANewClockButBorrowingStillAdvancesFrames() = runBlocking {
        val signal = AmbientMicSignal()
        var now = 1000L
        var reads = 0
        val starts = mutableListOf<Long>()
        val done = IllegalStateException("finished")
        val result = runCatching {
            streamAmbientMic(signal, refresh = {}, read = { discard ->
                when (++reads) {
                    2 -> { signal.report(true); signal.report(false); 1600 }
                    3 -> { check(discard); 0 }
                    7 -> throw done
                    else -> 1600
                }
            }, discardAfterGap = 2, onGap = { now += 90_000 }, healthy = {}, consume = { _, start ->
                if (reads != 5) starts.add(start)
            }, clock = { now }, pause = { now += it })
        }
        assertEquals(done, result.exceptionOrNull())
        assertEquals(listOf(900L, 91_100L, 91_300L), starts)
    }
}
