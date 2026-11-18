package com.locusable.admh.application.memory

import com.locusable.admh.data.memory.MemoryProcessingJob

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
    maxBatches: Int = 24,
): Boolean {
    require(maxBatches > 0)
    repeat(maxBatches) {
        val job = head() ?: return true
        if (process(job)) advance(job)
    }
    return head() == null
}
