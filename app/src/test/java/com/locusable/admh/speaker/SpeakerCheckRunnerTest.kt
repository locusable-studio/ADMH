package com.locusable.admh.speaker

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SpeakerCheckRunnerTest {
    @Test fun timeoutReturnsWhileNativeWorkStillHoldsItsSlot() = runBlocking {
        val runner = SpeakerCheckRunner(250)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val exited = CountDownLatch(1)
        try {
            try {
                runner.run {
                    entered.countDown()
                    try { release.await(5, TimeUnit.SECONDS) } finally { exited.countDown() }
                    1
                }
                fail("Expected timeout")
            } catch (_: SpeakerCheckTimeout) {}
            assertEquals(0, entered.count)
            assertEquals(1, exited.count)
            try { runner.run { fail("Must not overlap native work") }; fail("Expected busy") }
            catch (_: SpeakerCheckBusy) {}
        } finally { release.countDown() }
        assertTrue(exited.await(5, TimeUnit.SECONDS))
        withTimeout(5_000) {
            while (true) {
                try { assertEquals(2, runner.run { 2 }); break }
                catch (_: SpeakerCheckBusy) { delay(10) }
            }
        }
    }

    @Test fun callerCancellationIsNotReportedAsCheckTimeout() = runBlocking {
        val runner = SpeakerCheckRunner(5_000)
        try {
            withTimeout(100) { runner.run { delay(10_000) } }
            fail("Expected caller cancellation")
        } catch (_: TimeoutCancellationException) {}
    }

    @Test fun failuresArePropagatedAndAllowRetry() = runBlocking {
        val runner = SpeakerCheckRunner()
        val failure = IllegalStateException("mismatch")
        try { runner.run<Int> { throw failure }; fail("Expected failure") }
        catch (error: IllegalStateException) { assertEquals(failure.javaClass, error.javaClass); assertEquals(failure.message, error.message) }
        assertEquals(7, runner.run { 7 })
    }
}
