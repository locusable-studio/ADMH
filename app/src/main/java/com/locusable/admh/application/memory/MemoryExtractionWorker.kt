package com.locusable.admh.application.memory

import android.content.Context
import android.util.Log
import androidx.work.*
import com.locusable.admh.ai.*
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.session.ProcessingCheckpoint
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal object MemoryCardProcessing {
    private val lock = Mutex()
    suspend fun next(context: Context, cutoff: Long, config: AiConfig, checkConfig: suspend () -> Unit): Boolean = lock.withLock {
        val batch = MemoryStore.nextBatch(context,cutoff)
        if (batch == null) true
        else try {
            val journal = ProcessingCheckpoint(context, "cards:${batch.id}")
            MemoryExtractionAgent.summarize(context, batch, config, execution = TaskExecution(
                history = journal.read(), checkpoint = journal::write, tools = com.locusable.admh.application.memory.processingTools(context, cutoff), save = { value ->
                    checkConfig()
                    val receipt = JSONObject().put("status", "committed").put("batch_id", batch.id).put("cards", value.size)
                    MemoryStore.commit(context, batch, value) { journal.committed(this, receipt) }
                    receipt
                }))
            journal.complete()
            false
        } catch (e: CancellationException) { throw e }
        catch (e: com.locusable.admh.agent.AgentPausedException) { throw e }
        catch (e: Exception) { MemoryStore.failed(context,batch,ResponsesClient.userMessage(e)); throw e }
    }
}

class MemoryExtractionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!com.locusable.admh.data.AppStorage.available()) return Result.retry()
        if (!AiSettings.ready(applicationContext)) return Result.success()
        return try {
            val revision = AiSettings.changes.value
            val config = AiSettings.load(applicationContext)
            val cutoff = System.currentTimeMillis()
            repeat(24) {
                if (MemoryCardProcessing.next(applicationContext, cutoff, config) {
                    check(revision == AiSettings.changes.value && AiSettings.ready(applicationContext))
                }) return Result.success()
            }
            enqueue(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
            Result.success()
        } catch (e: CancellationException) { throw e }
        catch (e: com.locusable.admh.agent.AgentTurnLimitException) { Result.failure() }
        catch (e: Exception) {
            Log.w("MemoryExtraction", "failed type=${e.javaClass.simpleName}")
            Result.retry()
        }
    }
    companion object {
        fun enqueue(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
            WorkManager.getInstance(context).enqueueUniqueWork("memory-card-extraction", policy,
                OneTimeWorkRequestBuilder<MemoryExtractionWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
        }
    }
}
