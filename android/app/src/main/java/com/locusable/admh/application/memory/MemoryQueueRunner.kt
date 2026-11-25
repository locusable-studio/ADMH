package com.locusable.admh.application.memory

import com.locusable.admh.domain.memory.MEMORY_BATCHES_PER_RUN
import com.locusable.admh.data.memory.MemoryProcessingJob

private const val RUN_SLICE_NANOS = 90_000_000_000L

internal fun Exception.canReduceMemoryBatch() =
    this is com.locusable.admh.agent.AgentRequestLimitException ||
        this is com.locusable.admh.agent.AgentTurnLimitException ||
        this is com.locusable.admh.ai.RequestContextLimitException ||
        (this is com.locusable.admh.ai.AiHttpException && code == "context_length_exceeded")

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

internal fun nextMemoryStage(stage: String): String = when(stage) {
    "partition" -> "titles"
    "titles" -> "cards"
    "cards" -> "daily"
    "daily" -> "done"
    else -> error("Invalid queue stage")
}

internal suspend fun drainMemoryQueue(
    context: android.content.Context,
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
        val finished = try {
            process(job)
        } catch (error: Exception) {
            if (error.canReduceMemoryBatch()) {
                com.locusable.admh.data.memory.MemoryProcessingQueue.report(context, job,
                    com.locusable.admh.ai.ResponsesClient.userMessage(error))
            }
            throw error
        }
        com.locusable.admh.data.memory.MemoryProcessingQueue.report(context, job, "")
        if (finished) advance(job)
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
