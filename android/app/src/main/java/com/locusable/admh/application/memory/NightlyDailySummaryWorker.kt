package com.locusable.admh.application.memory

import com.locusable.admh.domain.memory.MEMORY_BATCHES_PER_RUN
import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.memory.DailyMemoryStore
import com.locusable.admh.data.session.ProcessingCheckpoint
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.work.WorkQueue
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class NightlyDailySummaryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = lock.withLock {
        val context = applicationContext
        val zone = ZoneId.of(inputData.getString("zone") ?: return Result.failure())
        val cutoff = inputData.getLong("cutoff", -1)
        if (cutoff < 0) return Result.failure()
        schedule(context)
        if (!AppStorage.available()) return Result.retry()
        val instant = java.time.Instant.ofEpochMilli(cutoff)
        val scheduledDay = MemoryDay(instant.atZone(zone).toLocalDate(), zone)
        if (!inputData.getBoolean("recovery", false)) DailyMemoryStore.enqueueNightly(context, scheduledDay, cutoff)
        if (!AiSettings.ready(context)) return Result.retry()
        val configRevision = AiSettings.changes.value
        val config = AiSettings.load(context)
        repeat(MEMORY_BATCHES_PER_RUN) {
            val original = DailyMemoryStore.next(context, cutoff) ?: return Result.success()
            try {
                processSummaryPrefix(original.rows.size) { size ->
                    val batch = if (size == original.rows.size) original else original.copy(rows = original.rows.take(size), last = false)
                    val journal = ProcessingCheckpoint(context, "daily-v2:$size:${batch.day}:${batch.revision}:${batch.cursorAt}:${batch.cursorId}")
                    val overview = if (batch.previous == null) dailyReviewOverview(context, batch) else batch.overview
                    DailySummarySkill.summarize(batch.copy(overview = overview), config, execution = TaskExecution(
                        history = journal.read(), checkpoint = journal::write,
                        commit = { value, receipt ->
                            check(configRevision == AiSettings.changes.value && AiSettings.ready(context))
                            receipt.put("date", batch.day.date.toString())
                            DailyMemoryStore.commit(context, batch, value) { journal.committed(this, receipt) }
                        },
                    ))
                    journal.complete()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                DailyMemoryStore.failed(context, original, ResponsesClient.userMessage(error))
                Log.w("DailySummary", "Nightly summary stopped for ${original.day.date}: ${error.javaClass.simpleName}")
                return Result.retry()
            }
        }
        Result.retry()
    }

    companion object {
        private val lock = Mutex()
        private val summaryTime = LocalTime.of(23, 30)

        internal suspend fun recover(context: Context) {
            val cutoff = DailyMemoryStore.pendingCutoff(context) ?: return
            WorkQueue.enqueue<NightlyDailySummaryWorker>(context, "memory-nightly-recovery-$cutoff",
                data = workDataOf("recovery" to true, "zone" to ZoneId.systemDefault().id, "cutoff" to cutoff), network = true)
        }

        internal fun schedule(context: Context) {
            val now = ZonedDateTime.now()
            val today = now.toLocalDate().atTime(summaryTime).atZone(now.zone)
            val next = if (today.isAfter(now)) today else today.plusDays(1)
            val cutoff = next.toInstant().toEpochMilli()
            val delaySeconds = ((cutoff - now.toInstant().toEpochMilli()) + 999) / 1000
            WorkQueue.enqueue<NightlyDailySummaryWorker>(
                context, "memory-nightly-summary-$cutoff",
                data = workDataOf("zone" to next.zone.id, "cutoff" to cutoff),
                network = true, delaySeconds = delaySeconds,
            )
        }
    }
}
