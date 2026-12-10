package com.locusable.admh.application.memory

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkerParameters
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.data.memory.ClosedTopicSummaries
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.data.session.ProcessingCheckpoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.locusable.admh.work.WorkQueue

class TopicSummaryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = runMemoryAgentWork(
        applicationContext, "TopicSummary",
        enqueueContinuation = { enqueue(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE) },
    ) { config, checkConfig ->
        drainMemoryBatches { next(applicationContext, config, checkConfig) }
    }

    companion object {
        private val lock = Mutex()

        internal suspend fun next(context: Context, config: AiConfig, checkConfig: suspend () -> Unit): Boolean = lock.withLock {
            val original = ClosedTopicSummaries.next(context) ?: return@withLock true
            val collectionPreferences = if (original.topic.summary.isBlank()) ConversationMemory.read(context) else null
            processSummaryPrefix(original.rows.size) { size ->
                val batch = if (size == original.rows.size) original else original.copy(rows = original.rows.take(size), last = false)
                val journal = ProcessingCheckpoint(context, "topic-v8:$size:${batch.topic.id}:${batch.topic.revision}:${batch.cursorAt}:${batch.cursorId}",
                    inputRevision = collectionPreferences?.revision)
                TopicSummarySkill.summarize(batch, config, collectionPreferences = collectionPreferences?.text.orEmpty(), execution = TaskExecution(
                    history = journal.read(),
                    checkpoint = journal::write,
                    commit = { value, receipt ->
                        checkConfig()
                        ClosedTopicSummaries.commit(context, batch, value) { journal.committed(this, receipt) }
                    },
                ))
                journal.complete()
                Log.i("TopicSummary", "sources=${batch.rows.size} finalized=${batch.last}")
            }
            false
        }

        internal fun enqueue(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
            WorkQueue.enqueue<TopicSummaryWorker>(context, "memory-topic-finalization", policy, network = true)
        }
    }
}
