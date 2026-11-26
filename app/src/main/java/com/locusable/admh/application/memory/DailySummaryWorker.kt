package com.locusable.admh.application.memory


import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkerParameters
import com.locusable.admh.data.memory.MemoryProcessingQueue
import com.locusable.admh.work.WorkQueue

class DailySummaryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = runMemoryAgentWork(
        applicationContext, "DailySummary",
        enqueueContinuation = { enqueue(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE) },
    ) { config, checkConfig ->
        drainMemoryQueue(
            head = { MemoryProcessingQueue.head(applicationContext, partition = false) },
            report = { job, error -> MemoryProcessingQueue.report(applicationContext, job, error) },
            advance = { job ->
                MemoryProcessingQueue.advance(applicationContext, job)
                if (job.stage == "daily") MemoryProcessingWorker.resumeHead(applicationContext)
            },
            process = { job ->
                Log.i("DailySummary", "job=${job.id} stage=${job.stage} start")
                when (job.stage) {
                    "titles" -> TopicSummaryWorker.next(applicationContext, config, checkConfig)
                    "cards" -> MemoryCardProcessing.next(applicationContext, job.cutoff, config, checkConfig)
                    "daily" -> true
                    else -> error("Invalid review stage")
                }
            },
        )
    }

    companion object {
        internal fun enqueue(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
            WorkQueue.enqueue<DailySummaryWorker>(context, "memory-daily-summary", policy, network = true)
        }
    }
}
