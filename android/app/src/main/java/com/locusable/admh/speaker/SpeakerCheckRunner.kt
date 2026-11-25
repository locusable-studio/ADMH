package com.locusable.admh.speaker

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*

internal class SpeakerCheckBusy : IllegalStateException()
internal class SpeakerCheckTimeout : IllegalStateException()

internal class SpeakerCheckRunner(private val timeoutMillis: Long = 90_000) {
    private val occupied = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun <T> run(block: suspend () -> T): T {
        if (!occupied.compareAndSet(false, true)) throw SpeakerCheckBusy()
        val task = scope.async(start = CoroutineStart.LAZY) { block() }
        task.invokeOnCompletion { occupied.set(false) }
        task.start()
        return try {
            withTimeout(timeoutMillis) { task.await() }
        } catch (error: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw SpeakerCheckTimeout()
        } finally {
            task.cancel()
        }
    }
}
