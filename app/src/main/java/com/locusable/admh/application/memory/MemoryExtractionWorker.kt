package com.locusable.admh.application.memory

import android.content.Context
import androidx.work.*
import java.util.concurrent.TimeUnit
import com.locusable.admh.ai.*
import com.locusable.admh.agent.AgentRequestLimitException
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.session.ProcessingCheckpoint
import com.locusable.admh.work.WorkQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object MemoryCardProcessing {
    private val lock = Mutex()
    suspend fun next(context: Context, cutoff: Long, config: AiConfig, checkConfig: suspend () -> Unit): Boolean = lock.withLock {
        val batch = MemoryStore.nextBatch(context,cutoff)
        if (batch == null) true
        else try {
            val journal = ProcessingCheckpoint(context, "cards:${batch.id}")
            MemoryExtractionSkill.summarize(context, batch, config, execution = TaskExecution(
                longTermMemory = com.locusable.admh.data.session.ConversationMemory.read(context).text,
                history = journal.read(), checkpoint = journal::write, tools = com.locusable.admh.application.memory.processingTools(context, cutoff), commit = { value, receipt ->
                    checkConfig()
                    receipt.put("batch_id", batch.id).put("cards", value.size)
                    val changedIds = MemoryStore.commit(context, batch, value) { journal.committed(this, receipt) }
                    if (changedIds.isNotEmpty()) {
                        com.locusable.admh.reminders.ReminderRecoveryWorker.enqueue(context)
                        changedIds.forEach { com.locusable.admh.application.reminders.ReminderDelivery.reconcile(context, it) }
                    }
                }))
            journal.complete()
            false
        } catch (e: CancellationException) { throw e }
        catch (e: com.locusable.admh.agent.AgentPausedException) { throw e }
        catch (e: Exception) {
            val terminal = e is AgentRequestLimitException || e is RequestContextLimitException ||
                e is com.locusable.admh.agent.AgentTurnLimitException
            MemoryStore.failed(context, batch, ResponsesClient.userMessage(e), terminal)
            if (terminal) false else throw e
        }
    }
}

class MemoryExtractionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!inputData.getBoolean(SCHEDULED, false)) return Result.success()
        return runMemoryAgentWork(
            applicationContext, "MemoryExtraction", enqueueContinuation = { enqueueContinuation(applicationContext) },
        ) { config, checkConfig ->
            val cutoff = System.currentTimeMillis()
            drainMemoryBatches { MemoryCardProcessing.next(applicationContext, cutoff, config, checkConfig) }
        }
    }

    companion object {
        private const val SCHEDULED = "scheduled"
        private const val INTERVAL_MINUTES = 30L

        internal suspend fun recover(context: Context) {
            val cutoff = System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(INTERVAL_MINUTES)
            if (MemoryStore.hasOverdueExtraction(context, cutoff)) enqueueContinuation(context, ExistingWorkPolicy.KEEP)
        }

        private fun enqueueContinuation(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE) {
            WorkQueue.enqueue<MemoryExtractionWorker>(
                context, "memory-card-extraction-continuation", policy,
                data = workDataOf(SCHEDULED to true), network = true,
            )
        }

        internal fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<MemoryExtractionWorker>(INTERVAL_MINUTES, TimeUnit.MINUTES)
                .setInitialDelay(INTERVAL_MINUTES, TimeUnit.MINUTES)
                .setInputData(workDataOf(SCHEDULED to true))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "memory-card-extraction-periodic", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
