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
import com.locusable.admh.application.agent.StructuredResultTool
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.prompts.AppPrompts
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.work.WorkQueue
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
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
                val batch = ConversationMemory.batch(context, base.through, through) ?: return
                val text = try {
                    consolidate(base, batch, config, request)
                } catch (error: Exception) {
                    val rejected = error is AgentPausedException || error is org.json.JSONException ||
                        error is IllegalArgumentException
                    if (!rejected) throw error
                    if (!isCurrent()) return
                    val attempts = ConversationMemory.recordRejection(context, base.revision, batch.through) ?: continue
                    if (attempts < 3) throw RejectedMemoryBatch(error)
                    android.util.Log.w("ConversationMemory", "Skipping rejected batch at ${batch.through}")
                    null
                }
                if (isCurrent()) ConversationMemory.replace(context, base.revision, text, batch.through)
            }
        }

        private suspend fun consolidate(
            base: ConversationMemory.Snapshot, batch: ConversationMemory.Batch, config: AiConfig,
            request: suspend (AiConfig, AiProfile, JSONObject) -> String,
        ): String? {
            val input = JSONObject().put("existingMemory", base.text).put("transcript", batch.transcript)
                .put("externalContext", batch.externalContext)
            val entries = if (batch.transcript.isBlank()) emptyList() else runTaskAgent(
                config, modelInput(input), resultTool(batch.externalContext), fixedInput = true, request = request,
                execution = TaskExecution(maxSteps = 1, maxOutputTokens = 2048, commit = { _, _ -> }),
            )
            if (entries.isEmpty()) return null
            return runTaskAgent(config, modelInput(JSONObject().put("existingMemory", base.text)
                .put("newMemories", JSONArray(entries)).put("today", java.time.LocalDate.now().toString())),
                consolidationTool(), fixedInput = true, request = request,
                execution = TaskExecution(maxSteps = 1, maxOutputTokens = 2048, commit = { _, _ -> }))
        }

        private fun modelInput(data: JSONObject) =
            JSONArray().put(JSONObject().put("role", "user").put("content", data.toString()))

        private fun consolidationTool() = StructuredResultTool(
            id = "consolidate_conversation_memory",
            instructions = AppPrompts.Skills.consolidateConversationMemory(),
            outputSchema = JsonSchema.obj("text" to JsonSchema.string()),
        ) { result ->
            result.getString("text").also {
                require(ConversationMemory.fits(it)) { "长期记忆全文不能超过500字" }
            }
        }

        private fun resultTool(externalContext: Boolean) = StructuredResultTool(
            id = "extract_conversation_memory",
            instructions = AppPrompts.Skills.conversationMemory(),
            outputSchema = JsonSchema.obj("entries" to JsonSchema.array(JsonSchema.obj(
                "description" to JsonSchema.string(),
                "body" to JsonSchema.string(),
                "type" to JsonSchema.string(),
                "importance" to JSONObject().put("type", "integer"),
                "evidence" to JsonSchema.string(),
                required = listOf("description", "body"),
            )).put("maxItems", 5)),
        ) { result ->
            val entries = result.getJSONArray("entries")
            (0 until entries.length()).mapNotNull { ConversationMemoryCandidate.accept(entries.getJSONObject(it), externalContext) }
        }

        internal suspend fun enqueue(context: Context) {
            try {
                if (!AiSettings.ready(context)) return
                val through = SessionStore.locked(context, ConversationMemory::latestPosition)
                if (through <= ConversationMemory.read(context).through) return
                WorkQueue.enqueue<ConversationMemoryWorker>(context, "conversation-long-term-memory",
                    ExistingWorkPolicy.APPEND_OR_REPLACE, data = workDataOf("through" to through), network = true)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                android.util.Log.w("ConversationMemory", "Could not schedule extraction: ${error.javaClass.simpleName}")
            }
        }
    }
}
