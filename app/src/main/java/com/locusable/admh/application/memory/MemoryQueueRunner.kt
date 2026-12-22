package com.locusable.admh.application.memory

import com.locusable.admh.agent.AgentRequestLimitException
import com.locusable.admh.ai.AiHttpException
import com.locusable.admh.ai.OutputLimitException
import com.locusable.admh.ai.RequestContextLimitException
import com.locusable.admh.domain.memory.MEMORY_BATCHES_PER_RUN

private const val RUN_SLICE_NANOS = 90_000_000_000L

private fun Exception.isContextLimit() =
    this is RequestContextLimitException || (this is AiHttpException && code == "context_length_exceeded")

internal fun Exception.isMemorySizeLimit() = this is OutputLimitException || isContextLimit()

internal fun Exception.canReduceMemoryBatch() =
    this is AgentRequestLimitException || isMemorySizeLimit()

internal suspend fun processSummaryPrefix(
    count: Int,
    onSingleLimit: suspend (Exception) -> Unit = { throw it },
    onReduce: suspend (Int) -> Unit = {},
    onInvalid: suspend (Int) -> Unit = {},
    reduceContext: suspend () -> Boolean = { false },
    process: suspend (Int) -> Unit,
) {
    require(count > 0)
    var size = count
    while (true) {
        try {
            process(size)
            return
        } catch (error: Exception) {
            if (!error.canReduceMemoryBatch()) throw error
            if (error.isContextLimit() && reduceContext()) continue
            if (size == 1) return onSingleLimit(error)
            if (error.isMemorySizeLimit()) {
                size /= 2
                onReduce(size)
            } else {
                // A protocol failure does not establish a capacity limit. Isolate the
                // head once instead of replaying every intermediate prefix.
                onInvalid(size)
                size = 1
            }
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
