package com.locusable.admh.application.intake

import android.content.Context
import androidx.work.*
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.application.conversation.ChatAgent
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.session.SessionStore
import kotlinx.coroutines.CancellationException
import com.locusable.admh.work.WorkQueue

class IntakeWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        if (!com.locusable.admh.data.AppStorage.available()) return Result.retry()
        if (inputData.getString("origin") != "new-record-v2") return Result.success()
        val id = inputData.getString("id") ?: return Result.failure()
        var record = CardRepository.get(applicationContext, id) ?: return Result.success()
        if (record.agentSessionId.isBlank() || record.archived || record.aiState !in setOf("pending", "awaiting_model")) return Result.success()
        val ready = AiSettings.ready(applicationContext)
        if (record.aiState == "awaiting_model") {
            if (!ready) return Result.success()
            if (!CardRepository.update(applicationContext, id, record.revision) { it.put("aiState", "pending") })
                return Result.success()
            record = CardRepository.get(applicationContext, id) ?: return Result.success()
            if (record.archived || record.aiState != "pending") return Result.success()
        }
        val network = applicationContext.getSystemService(android.net.ConnectivityManager::class.java)
        if (network.getNetworkCapabilities(network.activeNetwork)
                ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) != true) {
            SessionStore.finishInput(applicationContext, record,
                com.locusable.admh.appText(com.locusable.admh.R.string.chat_request_failed,
                    com.locusable.admh.appText(com.locusable.admh.R.string.network_error)))
            return Result.success()
        }
        return try {
            ChatAgent(applicationContext, record, AiSettings.load(applicationContext)).run()
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (error: com.locusable.admh.agent.AgentPausedException) {
            return Result.retry()
        } catch (error: Exception) {
            if (!AiSettings.ready(applicationContext)) return markAwaitingModels(id, record.revision)
            SessionStore.finishInput(applicationContext, record,
                com.locusable.admh.appText(com.locusable.admh.R.string.chat_request_failed, ResponsesClient.userMessage(error)))
            Result.failure()
        }
    }

    private suspend fun markAwaitingModels(id: String, revision: Int): Result {
        val source = CardRepository.get(applicationContext, id) ?: return Result.success()
        if (source.revision != revision) return Result.success()
        SessionStore.finishInput(applicationContext, source,
            com.locusable.admh.appText(com.locusable.admh.R.string.chat_ai_setup_required))
        return Result.success()
    }

    companion object {
        internal suspend fun recover(context: Context, modelReady: Boolean) {
            CardRepository.list(context).filter { !it.archived && it.agentSessionId.isNotBlank() }.forEach { record ->
                SessionStore.locked(context) {
                    val current = RecordStorage.read(context, record.id) ?: return@locked
                    if (current.archived || current.agentSessionId.isBlank()) return@locked
                    val runnable = when (current.aiState) {
                        "pending" -> true
                        "awaiting_model" -> modelReady
                        else -> false
                    }
                    if (runnable) enqueue(context, current.id)
                }
            }
        }
        internal fun workName(id: String) = "analyze-$id"

        internal fun cancel(context: Context, id: String): Operation =
            WorkManager.getInstance(context).cancelUniqueWork(workName(id))

        fun enqueue(context: Context, id: String, replace: Boolean = false) {
            WorkQueue.enqueue<IntakeWorker>(
                context, workName(id),
                if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                data = workDataOf("id" to id, "origin" to "new-record-v2"),
            )
        }
    }
}
