package com.locusable.admh.application.memory

import android.content.Context
import androidx.work.*
import com.locusable.admh.capture.AmbientChunk
import com.locusable.admh.work.WorkQueue
import com.locusable.admh.data.memory.JournalWork
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemoryDay
import java.time.Duration
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class MemoryProcessingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context,params) {
    override suspend fun doWork(): Result = lock.withLock {
        val context = applicationContext
        scheduleSummary(context)
        try {
            runMemoryAgentWork(context,"Journal", { enqueue(context,ExistingWorkPolicy.APPEND_OR_REPLACE) }) { config, check ->
                val cutoff = AmbientChunk.transcriptionCutoff(context,System.currentTimeMillis())
                drainMemoryBatches {
                    // A periodic wake or a running backlog can reach fresh speech before its timer.
                    if (batchReady(context)) JournalAgent.organize(context,cutoff,config,check) else true
                }
            }
        } finally {
            BlockLinkWorker.enqueue(context)
            WorkQueue.enqueue<JournalSummaryWorker>(context,"journal-daily",ExistingWorkPolicy.KEEP,network=true)
        }
    }

    companion object {
        private val lock = Mutex()
        internal suspend fun transcriptsChanged(context: Context) {
            val ready = try {
                batchReady(context)
            } catch (_: android.database.sqlite.SQLiteException) {
                // Keep the observer alive and let the worker retry storage access.
                true
            }
            if (ready) recover(context)
        }

        private suspend fun batchReady(context: Context): Boolean {
            val delay = SessionStore.read(context) {
                JournalWork.batchDelay(it,System.currentTimeMillis(),MemoryStore.lastTranscriptAt.value)
            } ?: return false
            if (delay == 0L) return true
            // Only replace the wake-up, never cancel an in-flight extraction.
            WorkQueue.enqueue<JournalRetryWorker>(context,"journal-transcripts",ExistingWorkPolicy.REPLACE,
                network=true,delaySeconds=(delay+999)/1000)
            return false
        }

        suspend fun recover(context: Context, reconnected: Boolean = false) {
            enqueue(context,if (reconnected) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP)
        }
        private fun enqueue(context: Context, policy: ExistingWorkPolicy) {
            WorkQueue.enqueue<MemoryProcessingWorker>(context,"journal-processing",policy,network=true)
        }
        internal fun nextSummary(now: ZonedDateTime): ZonedDateTime {
            val today = MemoryDay(now.toLocalDate(), now.zone)
            return if (now < today.summaryTime) today.summaryTime else today.copy(date = today.date.plusDays(1)).summaryTime
        }

        private fun scheduleSummary(context: Context) {
            val now = ZonedDateTime.now()
            val next = nextSummary(now)
            val delay = Duration.between(now, next)
            WorkQueue.enqueue<MemoryProcessingWorker>(context, "journal-summary-" + next.toEpochSecond(),
                network = true, delaySeconds = delay.seconds + if (delay.nano > 0) 1 else 0)
        }

        fun schedule(context: Context) {
            scheduleSummary(context)
            val work = WorkManager.getInstance(context)
            work.cancelUniqueWork("memory-card-extraction-periodic")
            work.cancelAllWorkByTag("com.locusable.admh.application.memory.JournalReviewWorker")
            work.enqueueUniquePeriodicWork("memory-processing-queue",ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<MemoryProcessingWorker>(15,TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.LINEAR,30,TimeUnit.SECONDS).build())
        }
    }
}

// A delayed wake-up must never occupy the unique processing queue.
class JournalRetryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context,params) {
    override suspend fun doWork(): Result {
        MemoryProcessingWorker.recover(applicationContext)
        return Result.success()
    }

    companion object {
        internal fun schedule(context: Context, delay: Long) {
            val at = (System.currentTimeMillis() + delay + 999) / 1000
            WorkQueue.enqueue<JournalRetryWorker>(context,"journal-wake-$at",
                network = true,delaySeconds = (delay + 999) / 1000)
        }

        internal suspend fun schedulePending(context: Context) {
            val now = System.currentTimeMillis()
            val at = SessionStore.read(context) { JournalWork.nextRetry(it,now) } ?: return
            schedule(context,at-now)
        }
    }
}

class JournalSummaryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context,params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        return runMemoryAgentWork(context,"JournalSummary", {
            WorkQueue.enqueue<JournalSummaryWorker>(context,"journal-daily",ExistingWorkPolicy.APPEND_OR_REPLACE,
                network = true)
        }) { _, check ->
            val now = ZonedDateTime.now()
            val cutoff = AmbientChunk.transcriptionCutoff(context, now.toInstant().toEpochMilli())
            // Earlier days can be complete even when the latest day still has untranscribed audio.
            val readyThrough = java.time.Instant.ofEpochMilli(cutoff).atZone(now.zone)
            JournalAgent.finishDueDays(context, check, readyThrough)
        }
    }
}
