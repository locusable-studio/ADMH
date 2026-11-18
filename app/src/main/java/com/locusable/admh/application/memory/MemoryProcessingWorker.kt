package com.locusable.admh.application.memory

import android.content.Context
import android.util.Log
import androidx.work.*
import com.locusable.admh.ai.*
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.data.memory.DailyMemoryStore
import com.locusable.admh.data.memory.MEMORY_PROCESSING_INTERVAL_MINUTES
import com.locusable.admh.data.memory.MemoryProcessingQueue
import com.locusable.admh.data.memory.MemoryTopics
import com.locusable.admh.data.session.ProcessingCheckpoint
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class MemoryProcessingWorker(context: Context, params: WorkerParameters): CoroutineWorker(context,params) {
    override suspend fun doWork(): Result = lock.withLock {
        if (!com.locusable.admh.data.AppStorage.available()) return@withLock Result.retry()
        var activeStage = "startup"
        try {
            MemoryProcessingQueue.enqueue(applicationContext,System.currentTimeMillis())
            if (!AiSettings.ready(applicationContext)) { Log.i("MemoryProcessing", "paused: model not configured"); return@withLock Result.success() }
            MemoryExtractionWorker.enqueue(applicationContext)
            TopicSummaryWorker.enqueue(applicationContext)
            val revision = AiSettings.changes.value
            val config = AiSettings.load(applicationContext)
            suspend fun checkConfig() { check(revision == AiSettings.changes.value && AiSettings.ready(applicationContext)) }
            val complete = drainMemoryQueue(
                head = { MemoryProcessingQueue.head(applicationContext) },
                advance = { MemoryProcessingQueue.advance(applicationContext,it) },
                process = { job ->
                activeStage = job.stage
                Log.i("MemoryProcessing", "job=${job.id} stage=${job.stage} cutoff=${job.cutoff} start")
                when (job.stage) {
                    "partition" -> {
                        val batch = MemoryTopics.next(applicationContext,job.cutoff)
                        if (batch == null) {
                            MemoryTopics.closeCompletedDays(applicationContext, job.cutoff)
                            TopicSummaryWorker.enqueue(applicationContext)
                            true
                        }
                        else {
                            val journal = ProcessingCheckpoint(applicationContext, "partition:${batch.memories.map { it.id }}")
                            val topics = TopicPartitionAgent.partition(batch, config, execution = TaskExecution(
                                history = journal.read(), checkpoint = journal::write, commit = { value, receipt ->
                                    checkConfig()
                                    receipt.put("groups", value.size)
                                    MemoryTopics.commit(applicationContext, batch, value) { journal.committed(this, receipt) }
                                }))
                            journal.complete()
                            TopicSummaryWorker.enqueue(applicationContext)
                            Log.i("MemoryProcessing", "partition sources=${batch.memories.size} groups=${topics.size} continues=${(topics.firstOrNull()?.continues == true)}")
                            false
                        }
                    }
                    "titles" -> TopicSummaryWorker.next(applicationContext, config, ::checkConfig)
                    "cards" -> {
                        val done = MemoryCardProcessing.next(applicationContext, job.cutoff, config, ::checkConfig)
                        if (done) DailyMemoryStore.enqueueCompletedDays(applicationContext, job)
                        done
                    }
                    "daily" -> {
                        val batch = DailyMemoryStore.next(applicationContext,job)
                        if (batch == null) true
                        else try {
                            val material = com.locusable.admh.application.memory.dailyReviewMaterial(applicationContext, batch)
                            val journal = ProcessingCheckpoint(applicationContext, "daily-narrative:${batch.day}:${batch.revision}:${batch.cursorAt}:${batch.cursorId}")
                            DailySummaryAgent.summarize(batch.copy(overview = material.overview), config, execution = TaskExecution(
                                history = journal.read(), checkpoint = journal::write,
                                tools = com.locusable.admh.application.memory.processingTools(applicationContext, batch.cutoff) + material.tools, commit = { value, receipt ->
                                    checkConfig()
                                    receipt.put("date", batch.day.date.toString())
                                    DailyMemoryStore.commit(applicationContext, batch, value) { journal.committed(this, receipt) }
                                }))
                            journal.complete()
                            false
                        } catch (e: CancellationException) { throw e }
                        catch (e: com.locusable.admh.agent.AgentPausedException) { throw e }
                        catch (e: Exception) { DailyMemoryStore.failed(applicationContext,batch,ResponsesClient.userMessage(e)); throw e }
                    }
                    else -> error("Invalid queue stage")
                }
            })
            Log.i("MemoryProcessing", "drain complete=$complete")
            if (!complete) enqueueContinuation(applicationContext)
            Result.success()
        } catch (e: CancellationException) { throw e }
        catch (e: com.locusable.admh.agent.AgentTurnLimitException) {
            Log.w("MemoryProcessing", "stage=$activeStage reached turn limit")
            Result.failure()
        }
        catch (e: com.locusable.admh.agent.AgentPausedException) {
            enqueueContinuation(applicationContext)
            Result.success()
        }
        catch (e: Exception) { Log.w("MemoryProcessing", "stage=$activeStage failed type=${e.javaClass.simpleName} reason=${ResponsesClient.userMessage(e)}"); Result.retry() }
    }
    companion object {
        private val lock = Mutex()
        suspend fun recover(context: Context) {
            TopicSummaryWorker.enqueue(context)
            val pending = MemoryProcessingQueue.head(context) ?: return
            Log.i("MemoryProcessing", "recover job=${pending.id} stage=${pending.stage}")
            MemoryExtractionWorker.enqueue(context)
            enqueueRecovery(context, ExistingWorkPolicy.REPLACE)
        }
        private fun enqueueContinuation(context: Context) = enqueueRecovery(context, ExistingWorkPolicy.APPEND_OR_REPLACE)
        private fun enqueueRecovery(context: Context, policy: ExistingWorkPolicy) {
            WorkManager.getInstance(context).enqueueUniqueWork("memory-processing-recovery", policy,
                OneTimeWorkRequestBuilder<MemoryProcessingWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.LINEAR,30,TimeUnit.SECONDS).build())
        }
        fun schedule(context: Context) {
            val work = WorkManager.getInstance(context)
            work.cancelUniqueWork("hourly-memory-summary")
            work.cancelUniqueWork("memory-topics-summary")
            work.enqueueUniquePeriodicWork("memory-processing-queue",ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<MemoryProcessingWorker>(MEMORY_PROCESSING_INTERVAL_MINUTES,TimeUnit.MINUTES)
                    .setInitialDelay(MEMORY_PROCESSING_INTERVAL_MINUTES,TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build())
        }
    }
}
