package com.locusable.admh.application.memory

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.locusable.admh.agent.AgentTurnLimitException
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.memory.ClosedTopicSummaries
import com.locusable.admh.data.session.ProcessingCheckpoint
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class TopicSummaryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!AppStorage.available()) return Result.retry()
        if (!AiSettings.ready(applicationContext)) return Result.success()
        return try {
            val revision = AiSettings.changes.value
            val config = AiSettings.load(applicationContext)
            repeat(24) {
                if (next(applicationContext, config) {
                    check(revision == AiSettings.changes.value && AiSettings.ready(applicationContext))
                }) return Result.success()
            }
            enqueue(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (_: AgentTurnLimitException) {
            Result.failure()
        } catch (error: Exception) {
            Log.w("TopicSummary", "failed type=${error.javaClass.simpleName}")
            Result.retry()
        }
    }

    companion object {
        private val lock = Mutex()

        internal suspend fun next(context: Context, config: AiConfig, checkConfig: suspend () -> Unit): Boolean = lock.withLock {
            val batch = ClosedTopicSummaries.next(context) ?: return@withLock true
            val journal = ProcessingCheckpoint(context, "topic:${batch.topic.id}:${batch.topic.revision}:${batch.cursorAt}:${batch.cursorId}")
            TopicSummaryAgent.summarize(batch, config, execution = TaskExecution(
                history = journal.read(),
                checkpoint = journal::write,
                commit = { value, receipt ->
                    checkConfig()
                    ClosedTopicSummaries.commit(context, batch, value) { journal.committed(this, receipt) }
                },
            ))
            journal.complete()
            Log.i("TopicSummary", "sources=${batch.rows.size} finalized=${batch.last}")
            false
        }

        internal fun enqueue(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
            WorkManager.getInstance(context).enqueueUniqueWork("memory-topic-finalization", policy,
                OneTimeWorkRequestBuilder<TopicSummaryWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
        }
    }
}
