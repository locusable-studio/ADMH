package com.locusable.admh.application.memory


import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkerParameters
import com.locusable.admh.agent.AgentPausedException
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.data.memory.DailyMemoryStore
import com.locusable.admh.data.memory.MemoryProcessingQueue
import com.locusable.admh.data.session.ProcessingCheckpoint
import kotlinx.coroutines.CancellationException
import com.locusable.admh.work.WorkQueue

class DailySummaryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = runMemoryAgentWork(
        applicationContext, "DailySummary",
        enqueueContinuation = { enqueue(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE) },
    ) { config, checkConfig ->
        drainMemoryQueue(
            head = { MemoryProcessingQueue.head(applicationContext, partition = false) },
            advance = { MemoryProcessingQueue.advance(applicationContext, it) },
            process = { job ->
                Log.i("DailySummary", "job=${job.id} stage=${job.stage} start")
                when (job.stage) {
                    "titles" -> TopicSummaryWorker.next(applicationContext, config, checkConfig)
                    "cards" -> {
                        val done = MemoryCardProcessing.next(applicationContext, job.cutoff, config, checkConfig)
                        if (done) DailyMemoryStore.enqueueCompletedDays(applicationContext, job)
                        done
                    }
                    "daily" -> {
                        val batch = DailyMemoryStore.next(applicationContext, job)
                        if (batch == null) true
                        else try {
                            val material = dailyReviewMaterial(applicationContext, batch)
                            val journal = ProcessingCheckpoint(applicationContext, "daily-narrative:${batch.day}:${batch.revision}:${batch.cursorAt}:${batch.cursorId}")
                            DailySummarySkill.summarize(batch.copy(overview = material.overview), config, execution = TaskExecution(
                                longTermMemory = com.locusable.admh.data.session.ConversationMemory.read(applicationContext).text,
                                history = journal.read(), checkpoint = journal::write,
                                tools = processingTools(applicationContext, batch.cutoff) + material.tools, commit = { value, receipt ->
                                    checkConfig()
                                    receipt.put("date", batch.day.date.toString())
                                    DailyMemoryStore.commit(applicationContext, batch, value) { journal.committed(this, receipt) }
                                }))
                            journal.complete()
                            false
                        } catch (e: CancellationException) { throw e }
                        catch (e: AgentPausedException) { throw e }
                        catch (e: Exception) { DailyMemoryStore.failed(applicationContext, batch, ResponsesClient.userMessage(e)); throw e }
                    }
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
