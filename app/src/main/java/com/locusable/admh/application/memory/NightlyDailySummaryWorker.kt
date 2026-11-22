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
        if (!AppStorage.available() || !AiSettings.ready(context)) return Result.success()
        val instant = java.time.Instant.ofEpochMilli(cutoff)
        val scheduledDay = MemoryDay(instant.atZone(zone).toLocalDate(), zone)
        val configRevision = AiSettings.changes.value
        val config = AiSettings.load(context)
        DailyMemoryStore.enqueueNightly(context, scheduledDay, cutoff)
        repeat(MEMORY_BATCHES_PER_RUN) {
            val batch = DailyMemoryStore.next(context, cutoff) ?: return Result.success()
            val journal = ProcessingCheckpoint(context, "daily-narrative:${batch.day}:${batch.revision}:${batch.cursorAt}:${batch.cursorId}")
            try {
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
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                DailyMemoryStore.failed(context, batch, ResponsesClient.userMessage(error))
                Log.w("DailySummary", "Nightly summary stopped for ${batch.day.date}: ${error.javaClass.simpleName}")
            }
        }
        Result.success()
    }

    companion object {
        private val lock = Mutex()
        private val summaryTime = LocalTime.of(23, 30)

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
