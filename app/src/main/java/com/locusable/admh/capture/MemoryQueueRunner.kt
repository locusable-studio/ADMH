package com.locusable.admh.capture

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
    maxSteps: Int = 24,
): Boolean {
    require(maxSteps > 0)
    repeat(maxSteps) {
        val job = head() ?: return true
        if (process(job)) advance(job)
    }
    return head() == null
}
