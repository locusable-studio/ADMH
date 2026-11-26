package com.locusable.admh.application.memory

import com.locusable.admh.agent.AgentPausedException
import com.locusable.admh.agent.AgentRequestLimitException
import com.locusable.admh.agent.AgentTurnLimitException
import com.locusable.admh.ai.AiHttpException
import com.locusable.admh.ai.AiTransportException
import com.locusable.admh.ai.RequestContextLimitException
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.data.memory.MemoryProcessingJob
import com.locusable.admh.domain.memory.MEMORY_BATCHES_PER_RUN
import java.io.IOException
import kotlinx.coroutines.CancellationException

private const val RUN_SLICE_NANOS = 90_000_000_000L

internal fun Exception.isMemoryContextLimit() =
    this is RequestContextLimitException || (this is AiHttpException && code == "context_length_exceeded")

internal fun Exception.canReduceMemoryBatch() =
    this is AgentRequestLimitException || this is AgentTurnLimitException || isMemoryContextLimit()

private fun queueFailureMessage(error: Exception): String = when (error) {
    is AiTransportException -> ResponsesClient.userMessage(error.cause as? IOException ?: error)
    is AiHttpException, is RequestContextLimitException, is AgentRequestLimitException, is IOException ->
        ResponsesClient.userMessage(error)
    else -> "记忆整理失败，待处理批次已保留。"
}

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
    head: suspend () -> MemoryProcessingJob?,
    report: suspend (MemoryProcessingJob, String) -> Unit,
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
        } catch (error: CancellationException) {
            throw error
        } catch (error: AgentPausedException) {
            throw error
        } catch (error: Exception) {
            try {
                report(job, queueFailureMessage(error))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (reportError: Exception) {
                if (error !== reportError) error.addSuppressed(reportError)
            }
            throw error
        }
        report(job, "")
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
