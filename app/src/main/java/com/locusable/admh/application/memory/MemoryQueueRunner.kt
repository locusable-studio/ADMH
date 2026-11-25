package com.locusable.admh.application.memory

import com.locusable.admh.domain.memory.MEMORY_BATCHES_PER_RUN
import com.locusable.admh.data.memory.MemoryProcessingJob

private const val RUN_SLICE_NANOS = 90_000_000_000L

internal fun nextMemoryStage(stage: String): String = when(stage) {
    "partition" -> "titles"
    "titles" -> "cards"
    "cards" -> "daily"
    "daily" -> "done"
    else -> error("Invalid queue stage")
}

internal suspend fun drainMemoryQueue(
    head: suspend () -> MemoryProcessingJob?,
    advance: suspend (MemoryProcessingJob) -> Unit,
    process: suspend (MemoryProcessingJob) -> Boolean,
    maxBatches: Int = MEMORY_BATCHES_PER_RUN,
): Boolean {
    require(maxBatches > 0)
    val started = System.nanoTime()
    repeat(maxBatches) {
        if (System.nanoTime() - started >= RUN_SLICE_NANOS) return false
        val job = head() ?: return true
        if (process(job)) advance(job)
    }
    return head() == null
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
