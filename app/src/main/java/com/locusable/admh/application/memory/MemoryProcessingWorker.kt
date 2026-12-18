package com.locusable.admh.application.memory

import android.content.Context
import androidx.work.*
import com.locusable.admh.capture.AmbientChunk
import com.locusable.admh.work.WorkQueue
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
                drainMemoryBatches { JournalAgent.organize(context,cutoff,config,check) }
            }
        } finally {
            WorkQueue.enqueue<JournalReviewWorker>(context,"journal-review",ExistingWorkPolicy.APPEND_OR_REPLACE,network=true)
            BlockLinkWorker.enqueue(context)
            WorkQueue.enqueue<JournalSummaryWorker>(context,"journal-daily",ExistingWorkPolicy.KEEP,network=true)
        }
    }

    companion object {
        private val lock = Mutex()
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
            work.enqueueUniquePeriodicWork("memory-processing-queue",ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<MemoryProcessingWorker>(15,TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS).build())
        }
    }
}

class JournalReviewWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context,params) {
    companion object { private val lock = Mutex() }

    override suspend fun doWork(): Result = lock.withLock {
        val context = applicationContext
        fun schedule(due: Long) {
            val delay = ((due - System.currentTimeMillis() + 999) / 1000).coerceAtLeast(30)
            WorkQueue.enqueue<JournalReviewWorker>(context,"journal-review-$due",network=true,delaySeconds=delay)
        }
        runMemoryAgentWork(context,"JournalReview", {
            WorkQueue.enqueue<JournalReviewWorker>(context,"journal-review",ExistingWorkPolicy.APPEND_OR_REPLACE,network=true)
        }) { config, check ->
            val cutoff = AmbientChunk.transcriptionCutoff(context,System.currentTimeMillis())
            drainMemoryBatches {
                val done = EventReview.run(context,cutoff,config,check,::schedule)
                if (!done) WorkQueue.enqueue<JournalSummaryWorker>(context,"journal-daily",
                    ExistingWorkPolicy.APPEND_OR_REPLACE,network=true)
                done
            }
        }
    }
}

class JournalSummaryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context,params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        var from = inputData.getLong("summary_from", Long.MIN_VALUE)
        return runMemoryAgentWork(context,"JournalSummary", {
            WorkQueue.enqueue<JournalSummaryWorker>(context,"journal-daily",ExistingWorkPolicy.APPEND_OR_REPLACE,
                data = workDataOf("summary_from" to from), network = true)
        }) { _, check ->
            val now = ZonedDateTime.now()
            val boundary = MemoryDay(now.toLocalDate(), now.zone).summaryTime
            val due = if (now < boundary) boundary.minusDays(1) else boundary
            val cutoff = AmbientChunk.transcriptionCutoff(context, System.currentTimeMillis())
            if (cutoff < due.toInstant().toEpochMilli()) return@runMemoryAgentWork true
            JournalAgent.finishDueDays(context, check, now, from, resumeAt = { from = it })
        }
    }
}
