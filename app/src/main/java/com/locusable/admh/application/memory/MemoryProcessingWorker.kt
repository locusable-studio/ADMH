package com.locusable.admh.application.memory

import android.content.Context
import android.util.Log
import androidx.work.*
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.ai.ResponsesClient
import org.json.JSONObject
import com.locusable.admh.capture.AmbientChunk
import com.locusable.admh.data.memory.MEMORY_PROCESSING_INTERVAL_MINUTES
import com.locusable.admh.data.memory.MemoryProcessingQueue
import com.locusable.admh.data.memory.MemoryTopics
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.data.session.ProcessingCheckpoint
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.locusable.admh.work.WorkQueue

class MemoryProcessingWorker(context: Context, params: WorkerParameters): CoroutineWorker(context,params) {
    override suspend fun doWork(): Result = lock.withLock {
        runMemoryAgentWork(
            applicationContext, "MemoryProcessing",
            enqueueContinuation = { enqueueRecovery(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE) },
            beforeModelCheck = {
                if ("memory-processing-periodic" in tags) {
                    MemoryProcessingQueue.enqueue(applicationContext, System.currentTimeMillis())
                }
            },
        ) { config, checkConfig ->
            DailySummaryWorker.enqueue(applicationContext)
            TopicSummaryWorker.enqueue(applicationContext)
            drainMemoryQueue(
                head = { MemoryProcessingQueue.head(applicationContext, partition = true) },
                report = { job, error -> MemoryProcessingQueue.report(applicationContext, job, error) },
                advance = { job ->
                    MemoryProcessingQueue.advance(applicationContext, job)
                    DailySummaryWorker.enqueue(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
                },
                process = { job ->
                    Log.i("MemoryProcessing", "job=${job.id} stage=${job.stage} cutoff=${job.cutoff} start")
                    val cutoff = AmbientChunk.transcriptionCutoff(applicationContext, job.cutoff)
                    val batch = MemoryTopics.next(applicationContext, cutoff)
                    val deferred = batch != null && MemoryTopics.isDeferredTail(applicationContext, batch)
                    if (batch == null) {
                        MemoryTopics.closeIdleTopics(applicationContext, cutoff)
                        TopicSummaryWorker.enqueue(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
                        true
                    } else if (deferred && batch.canDeferTail && !batch.endsAtSilence && batch.overflow == null) {
                        true
                    } else {
                        val input = if (deferred) batch.copy(canDeferTail = false, overflow = null) else batch
                        val collectionPreferences = ConversationMemory.read(applicationContext)
                        partitionWithContextFallback(input) { candidate ->
                            val revisions = candidate.recentTopics.map { "${it.topic.id}:${it.topic.revision}" }
                            val journal = ProcessingCheckpoint(applicationContext,
                                "partition-v9:$revisions:${candidate.endsAtSilence}:${candidate.memories.map { it.id }}",
                                inputRevision = collectionPreferences.revision)
                            val diagnostics = TopicPartitionDiagnostics(applicationContext, journal.id, job.id, candidate.memories.size)
                            var validated = false
                            val partition = TopicPartitionSkill.partition(candidate, config, collectionPreferences = collectionPreferences.text, request = { ai, profile, request ->
                                validated = false
                                diagnostics.requestStarted()
                                val response = try {
                                    ResponsesClient.request(ai, profile, request)
                                } catch (error: Exception) {
                                    diagnostics.requestFinished(null, error)
                                    throw error
                                }
                                diagnostics.requestFinished(runCatching { JSONObject(response) }.getOrNull())
                                response
                            }, execution = TaskExecution(
                                history = journal.read(), checkpoint = journal::write,
                                onToolFailure = { error -> if (!validated) diagnostics.toolRejected(error) },
                                commit = { value, receipt ->
                                    validated = true
                                    diagnostics.validated()
                                    try {
                                        checkConfig()
                                        receipt.put("groups", value.topics.size)
                                        MemoryTopics.commit(applicationContext, candidate, value.topics, value.pendingFrom) { journal.committed(this, receipt) }
                                    } catch (error: Exception) {
                                        diagnostics.writeFailed(error)
                                        throw error
                                    }
                                    diagnostics.committed(value.topics.size)
                                },
                            ))
                            val topics = partition.topics
                            journal.complete()
                            TopicSummaryWorker.enqueue(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
                            Log.i("MemoryProcessing", "partition sources=${candidate.memories.size} groups=${topics.size} continues=${topics.count { it.continuationId != null }} endsAtSilence=${candidate.endsAtSilence}")
                            candidate.memories.size == batch.memories.size &&
                                partition.pendingFrom != null && candidate.overflow == null
                        }
                    }
                },
            )
        }
    }
    companion object {
        private val lock = Mutex()
        suspend fun recover(context: Context, reconnected: Boolean = false) {
            NightlyDailySummaryWorker.recover(context)
            val policy = if (reconnected) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            TopicSummaryWorker.enqueue(context)
            DailySummaryWorker.enqueue(context, policy)
            MemoryProcessingQueue.enqueue(context, System.currentTimeMillis())
            val pending = MemoryProcessingQueue.head(context, partition = true) ?: return
            Log.i("MemoryProcessing", "recover job=${pending.id} stage=${pending.stage}")
            enqueueRecovery(context, policy)
        }
        internal suspend fun resumeHead(context: Context) {
            if (MemoryProcessingQueue.head(context, partition = true) != null) {
                enqueueRecovery(context, ExistingWorkPolicy.APPEND_OR_REPLACE)
            }
        }
        private fun enqueueRecovery(context: Context, policy: ExistingWorkPolicy) {
            WorkQueue.enqueue<MemoryProcessingWorker>(context, "memory-processing-recovery", policy, network = true)
        }
        fun schedule(context: Context) {
            NightlyDailySummaryWorker.start(context)
            MemoryExtractionWorker.schedule(context)
            val work = WorkManager.getInstance(context)
            work.enqueueUniquePeriodicWork("memory-processing-queue",ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<MemoryProcessingWorker>(MEMORY_PROCESSING_INTERVAL_MINUTES,TimeUnit.MINUTES)
                    .addTag("memory-processing-periodic")
                    .setInitialDelay(MEMORY_PROCESSING_INTERVAL_MINUTES,TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build())
        }
    }
}
