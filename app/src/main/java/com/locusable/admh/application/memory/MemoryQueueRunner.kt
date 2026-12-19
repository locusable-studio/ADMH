package com.locusable.admh.application.memory

import com.locusable.admh.agent.AgentRequestLimitException
import com.locusable.admh.ai.AiHttpException
import com.locusable.admh.ai.OutputLimitException
import com.locusable.admh.ai.RequestContextLimitException
import com.locusable.admh.domain.memory.MEMORY_BATCHES_PER_RUN

private const val RUN_SLICE_NANOS = 90_000_000_000L

internal fun Exception.isMemorySizeLimit() =
    this is OutputLimitException || this is RequestContextLimitException || (this is AiHttpException && code == "context_length_exceeded")

internal fun Exception.canReduceMemoryBatch() =
    this is AgentRequestLimitException || isMemorySizeLimit()

internal suspend fun processSummaryPrefix(count: Int, process: suspend (Int) -> Unit) {
    var size = count
    while (true) {
        try {
            process(size)
            return
        } catch (error: Exception) {
            if (!error.canReduceMemoryBatch() || size <= 1) throw error
            size /= 2
        }
    }
}

internal suspend fun drainJournalBatches(organize: suspend (Int) -> Boolean): Boolean {
    var deferred = 0
    return drainMemoryBatches {
        try {
            organize(deferred)
        } catch (_: OutputLimitException) {
            // Prefix reduction already tried one segment. Leave it pending for the next periodic run.
            deferred++
            false
        }
    }
}

internal suspend fun drainMemoryBatches(
    maxBatches: Int = MEMORY_BATCHES_PER_RUN,
    next: suspend () -> Boolean,
): Boolean {
    require(maxBatches > 0)
    val started = System.nanoTime()
    repeat(maxBatches) {
        if (System.nanoTime() - started >= RUN_SLICE_NANOS) return false
        if (next()) return true
    }
    return false
}
