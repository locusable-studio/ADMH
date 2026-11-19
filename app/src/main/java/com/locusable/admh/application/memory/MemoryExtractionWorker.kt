package com.locusable.admh.application.memory

import android.content.Context
import android.util.Log
import androidx.work.*
import com.locusable.admh.ai.*
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.session.ProcessingCheckpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.locusable.admh.work.WorkQueue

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
        catch (e: Exception) { MemoryStore.failed(context,batch,ResponsesClient.userMessage(e)); throw e }
    }
}

class MemoryExtractionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = runMemoryAgentWork(
        applicationContext, "MemoryExtraction",
        enqueueContinuation = { enqueue(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE) },
    ) { config, checkConfig ->
        val cutoff = System.currentTimeMillis()
        drainMemoryBatches { MemoryCardProcessing.next(applicationContext, cutoff, config, checkConfig) }
    }

    companion object {
        fun enqueue(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
            WorkQueue.enqueue<MemoryExtractionWorker>(context, "memory-card-extraction", policy, network = true)
        }
    }
}
