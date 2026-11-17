package com.locusable.admh.capture

import com.locusable.admh.application.memory.TopicPartitioner

import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.memory.MemoryTopics
import com.locusable.admh.data.memory.DailyMemoryStore
import com.locusable.admh.application.memory.DailyMemorySummarizer
import com.locusable.admh.data.memory.ClosedTopicSummaries
import com.locusable.admh.application.memory.ClosedTopicSummarizer

import android.content.Context
import android.util.Log
import android.database.sqlite.SQLiteDatabase
import androidx.work.*
import com.locusable.admh.ai.*
import com.locusable.admh.data.harness.HarnessStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

internal fun SQLiteDatabase.createMemoryProcessingQueue() {
    execSQL("CREATE TABLE memory_processing_queue (id INTEGER PRIMARY KEY AUTOINCREMENT, slot INTEGER NOT NULL UNIQUE, cutoff INTEGER NOT NULL, stage TEXT NOT NULL DEFAULT 'partition' CHECK(stage IN ('partition','titles','cards','daily','done')))")
    execSQL("CREATE INDEX memory_processing_pending ON memory_processing_queue(id) WHERE stage!='done'")
    execSQL("CREATE INDEX memory_topic_titles_pending ON memory_topic(started_at,id) WHERE closed=1 AND title=''")
    execSQL("CREATE TABLE memory_topic_draft (topic_id TEXT PRIMARY KEY NOT NULL REFERENCES memory_topic(id) ON DELETE CASCADE, cursor_at INTEGER NOT NULL, cursor_id TEXT NOT NULL, title TEXT NOT NULL, summary TEXT NOT NULL)")
}

internal data class MemoryProcessingJob(val id: Long, val cutoff: Long, val stage: String)
internal const val MEMORY_PROCESSING_INTERVAL_MINUTES = 15L

internal object MemoryProcessingQueue {
    private const val INTERVAL = MEMORY_PROCESSING_INTERVAL_MINUTES * 60_000L
    suspend fun enqueue(context: Context, now: Long) = HarnessStore.locked(context) { db ->
        db.execSQL("INSERT OR IGNORE INTO memory_processing_queue(slot,cutoff) VALUES (?,?)",arrayOf(now/INTERVAL,now))
    }
    suspend fun head(context: Context): MemoryProcessingJob? = HarnessStore.locked(context) { db ->
        db.rawQuery("SELECT id,cutoff,stage FROM memory_processing_queue WHERE stage!='done' ORDER BY id LIMIT 1",null).use {
            if (it.moveToFirst()) MemoryProcessingJob(it.getLong(0),it.getLong(1),it.getString(2)) else null
        }
    }
    suspend fun advance(context: Context, job: MemoryProcessingJob) = HarnessStore.locked(context) { db ->
        val stage = nextMemoryStage(job.stage)
        db.execSQL("UPDATE memory_processing_queue SET stage=? WHERE id=? AND stage=?",arrayOf(stage,job.id,job.stage))
    }
}

class MemoryProcessingWorker(context: Context, params: WorkerParameters): CoroutineWorker(context,params) {
    override suspend fun doWork(): Result = lock.withLock {
        var activeStage = "startup"
        try {
            MemoryProcessingQueue.enqueue(applicationContext,System.currentTimeMillis())
            if (!AiSettings.ready(applicationContext)) { Log.i("MemoryProcessing", "paused: model not configured"); return@withLock Result.success() }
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
                        if (batch == null) { MemoryTopics.closeCompletedDays(applicationContext, job.cutoff); true }
                        else {
                            val topics = TopicPartitioner.partition(batch,config)
                            checkConfig()
                            MemoryTopics.commit(applicationContext,batch,topics)
                            Log.i("MemoryProcessing", "partition sources=${batch.memories.size} groups=${topics.size} continues=${(topics.firstOrNull()?.continues == true)}")
                            false
                        }
                    }
                    "titles" -> {
                        val batch = ClosedTopicSummaries.next(applicationContext)
                        if (batch == null) true
                        else {
                            val text = ClosedTopicSummarizer.summarize(batch,config)
                            checkConfig()
                            ClosedTopicSummaries.commit(applicationContext,batch,text)
                            false
                        }
                    }
                    "cards" -> {
                        val batch = MemoryStore.nextBatch(applicationContext,job.cutoff)
                        if (batch == null) { DailyMemoryStore.enqueueCompletedDays(applicationContext,job); true }
                        else try {
                            val cards = MemorySummarizer.summarize(applicationContext,batch,config)
                            checkConfig()
                            MemoryStore.commit(applicationContext,batch,cards)
                            false
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { MemoryStore.failed(applicationContext,batch,ResponsesClient.userMessage(e)); throw e }
                    }
                    "daily" -> {
                        val batch = DailyMemoryStore.next(applicationContext,job)
                        if (batch == null) true
                        else try {
                            val result = DailyMemorySummarizer.summarize(batch,config)
                            checkConfig()
                            DailyMemoryStore.commit(applicationContext,batch,result)
                            false
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { DailyMemoryStore.failed(applicationContext,batch,ResponsesClient.userMessage(e)); throw e }
                    }
                    else -> error("Invalid queue stage")
                }
            })
            Log.i("MemoryProcessing", "drain complete=$complete")
            if (!complete) enqueueContinuation(applicationContext)
            Result.success()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Log.w("MemoryProcessing", "stage=$activeStage failed type=${e.javaClass.simpleName} reason=${ResponsesClient.userMessage(e)}"); Result.retry() }
    }
    companion object {
        private val lock = Mutex()
        suspend fun recover(context: Context) {
            val pending = MemoryProcessingQueue.head(context) ?: return
            Log.i("MemoryProcessing", "recover job=${pending.id} stage=${pending.stage}")
            enqueueRecovery(context, ExistingWorkPolicy.KEEP)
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
