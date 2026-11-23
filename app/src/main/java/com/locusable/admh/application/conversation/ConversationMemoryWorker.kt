package com.locusable.admh.application.conversation

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.locusable.admh.agent.AgentPausedException
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.work.WorkQueue
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

private class RejectedMemoryBatch(cause: Exception) : Exception(cause)

class ConversationMemoryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        val through = inputData.getLong("through", 0)
        if (through <= 0 || !AiSettings.ready(context)) return Result.success()
        if (!AppStorage.available()) return Result.retry()
        return try {
            val settingsRevision = AiSettings.changes.value
            val config = AiSettings.load(context)
            extract(context, through, config, isCurrent = { AiSettings.changes.value == settingsRevision })
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (_: RejectedMemoryBatch) {
            Result.retry()
        } catch (error: Exception) {
            android.util.Log.w("ConversationMemory", "Extraction failed: ${error.javaClass.simpleName}")
            if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }

    companion object {
        internal suspend fun extract(
            context: Context, through: Long, config: AiConfig,
            isCurrent: () -> Boolean = { true },
            request: suspend (AiConfig, AiProfile, JSONObject) -> String = ResponsesClient::request,
        ) {
            while (isCurrent()) {
                val base = ConversationMemory.read(context)
                if (base.through >= through) return
                val rejected = ConversationMemory.rejection(context)
                if (rejected != null && rejected.attempts >= 3) {
                    if (through <= rejected.through) return
                    ConversationMemory.replace(context, base.revision, null, rejected.through, rejected.offset)
                    continue
                }
                val batch = ConversationMemory.batch(context, base.through, through, base.offset) ?: return
                val text = try {
                    ConversationMemorySkill.consolidate(base, batch, config, request)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    // Transport/provider failures use the worker's bounded retries, not a durable
                    // rejection of this input. A later enqueue must still be able to recover.
                    val rejected = error is AgentPausedException || error is org.json.JSONException ||
                        error is IllegalArgumentException
                    if (!rejected) throw error
                    if (!isCurrent()) return
                    val attempts = ConversationMemory.recordRejection(context, base.revision, batch.through,
                        batch.offset, error.javaClass.simpleName) ?: continue
                    if (attempts < 3) throw RejectedMemoryBatch(error)
                    android.util.Log.w("ConversationMemory", "Skipped rejected batch at ${batch.through}:${batch.offset}")
                    continue
                }
                if (isCurrent()) ConversationMemory.replace(context, base.revision, text, batch.through, batch.offset)
            }
        }

        internal suspend fun enqueue(context: Context) {
            try {
                if (!AiSettings.ready(context)) return
                schedule(context)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                android.util.Log.w("ConversationMemory", "Could not schedule extraction: ${error.javaClass.simpleName}")
            }
        }
        private suspend fun schedule(context: Context) {
            val through = SessionStore.locked(context, ConversationMemory::latestPosition)
            if (through <= ConversationMemory.read(context).through) return
            WorkQueue.enqueue<ConversationMemoryWorker>(context, "conversation-long-term-memory",
                ExistingWorkPolicy.APPEND_OR_REPLACE, data = workDataOf("through" to through), network = true)
        }
    }
}
