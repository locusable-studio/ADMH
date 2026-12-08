package com.locusable.admh.application.memory

import com.locusable.admh.domain.memory.MEMORY_BATCHES_PER_RUN
import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.memory.DailyMemoryStore
import com.locusable.admh.data.memory.DailySnapshotChangedException
import com.locusable.admh.data.session.ProcessingCheckpoint
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.work.WorkQueue
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class NightlyDailySummaryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = lock.withLock {
        val context = applicationContext
        val catchUp = inputData.getBoolean("catch_up", false)
        val recovery = inputData.getBoolean("recovery", false)
        val cutoff = inputData.getLong("cutoff", -1)
        if (!catchUp && cutoff < 0) return Result.failure()
        schedule(context)
        if (!AppStorage.available()) return Result.retry()
        val now = System.currentTimeMillis()
        if (cutoff > now) return Result.retry()
        val through = if (recovery) cutoff else now
        if (!recovery) {
            val zone = if (catchUp) ZoneId.systemDefault() else ZoneId.of(inputData.getString("zone") ?: return Result.failure())
            if (cutoff >= 0) {
                val scheduledDay = MemoryDay(Instant.ofEpochMilli(cutoff).atZone(zone).toLocalDate(), zone)
                DailyMemoryStore.enqueueNightly(context, scheduledDay, cutoff)
            }
            DailyMemoryStore.enqueueMissedDays(context, zone, now)
        }
        if (DailyMemoryStore.pendingCutoff(context) == null) return Result.success()
        if (!AiSettings.ready(context)) return Result.retry()
        val configRevision = AiSettings.changes.value
        val config = AiSettings.load(context)
        repeat(MEMORY_BATCHES_PER_RUN) {
            val original = DailyMemoryStore.next(context, through) ?: return Result.success()
            try {
                val prepared = if (original.previous == null) original.copy(overview = dailyReviewOverview(context, original)) else original
                processDailySummaryPrefix(prepared) { batch ->
                    val noOverview = if (prepared.overview.length() != 0 && batch.overview.length() == 0) ":no-overview" else ""
                    val journal = ProcessingCheckpoint(context,
                        "daily-v3:${batch.rows.size}:${batch.day}:${batch.revision}:${batch.cursorAt}:${batch.cursorId}$noOverview")
                    try {
                        DailySummarySkill.summarize(batch, config, execution = TaskExecution(
                            history = journal.read(), checkpoint = journal::write,
                            commit = { value, receipt ->
                                check(configRevision == AiSettings.changes.value && AiSettings.ready(context))
                                receipt.put("date", batch.day.date.toString())
                                DailyMemoryStore.commit(context, batch, value) { journal.committed(this, receipt) }
                            },
                        ))
                    } catch (_: DailySnapshotChangedException) {
                        // A late transcript superseded this snapshot. Fetch the new revision on the next iteration.
                    } catch (error: Exception) {
                        if (batch.overview.length() != 0 && error.isMemoryContextLimit()) journal.complete()
                        throw error
                    }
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

        internal suspend fun recover(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
            val cutoff = DailyMemoryStore.pendingCutoff(context) ?: return
            WorkQueue.enqueue<NightlyDailySummaryWorker>(context, "memory-nightly-recovery-$cutoff", policy,
                data = workDataOf("recovery" to true, "zone" to ZoneId.systemDefault().id, "cutoff" to cutoff), network = true)
        }

        internal fun start(context: Context) {
            schedule(context)
            WorkQueue.enqueue<NightlyDailySummaryWorker>(context, "memory-nightly-catch-up",
                data = workDataOf("catch_up" to true), network = true)
        }

        private fun schedule(context: Context) {
            val now = ZonedDateTime.now()
            val nowMillis = now.toInstant().toEpochMilli()
            val today = MemoryDay(now.toLocalDate(), now.zone)
            val next = if (today.summaryCutoff > nowMillis) today else today.copy(date = today.date.plusDays(1))
            val cutoff = next.summaryCutoff
            val delaySeconds = (cutoff - nowMillis + 999) / 1000
            WorkQueue.enqueue<NightlyDailySummaryWorker>(
                context, "memory-nightly-summary-$cutoff",
                data = workDataOf("zone" to next.zone.id, "cutoff" to cutoff),
                network = true, delaySeconds = delaySeconds,
            )
        }
    }
}
