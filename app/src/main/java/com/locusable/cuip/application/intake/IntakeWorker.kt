package com.locusable.cuip.application.intake

import android.content.Context
import androidx.work.*
import com.locusable.cuip.agent.IntakeAgent
import com.locusable.cuip.ai.AiConfig
import com.locusable.cuip.ai.AiHttpException
import com.locusable.cuip.ai.AiProfile
import com.locusable.cuip.ai.AuthorizationReviewProtocol
import com.locusable.cuip.domain.authorization.AuthorizationOutcome
import com.locusable.cuip.ai.AiSettings
import com.locusable.cuip.ai.ContentAnalysis
import com.locusable.cuip.ai.IntakeModelRequest
import com.locusable.cuip.ai.IntakeCompletionReview
import com.locusable.cuip.ai.ResponsesClient
import com.locusable.cuip.application.conversation.ConversationCoordinator
import com.locusable.cuip.data.CardRepository
import com.locusable.cuip.data.memory.CardMemoryRepository
import com.locusable.cuip.domain.memory.CardMemory
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

open class IntakeWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        if (inputData.getString("origin") != "new-record-v2") return Result.success()
        val id = inputData.getString("id") ?: return Result.failure()
        var record = CardRepository.get(applicationContext, id) ?: return Result.success()
        if (record.archived || record.aiState != "pending") return Result.success()
        if (!AiSettings.ready(applicationContext)) return markAwaitingModels(id, record.revision)
        var executor: IntakeToolExecutor? = null
        return try {
            val settingsRevision = AiSettings.changes.value
            val general = AiSettings.load(applicationContext)
            val conversation = ConversationCoordinator.conversationContext(applicationContext, id)
            val messages = ConversationCoordinator.modelMessages(applicationContext, record)
            var decisionContext = messages
            suspend fun checkSettings() {
                check(AiSettings.ready(applicationContext) && AiSettings.changes.value == settingsRevision) { "AI 配置已变更" }
            }
            suspend fun requestModel(phase: String, config: AiConfig, profile: AiProfile, request: org.json.JSONObject): String {
                val started = android.os.SystemClock.elapsedRealtime()
                android.util.Log.d("CuipIntake", "phase=$phase started")
                return try {
                    ResponsesClient.request(config, profile, request).also {
                        android.util.Log.d("CuipIntake", "phase=$phase elapsedMs=${android.os.SystemClock.elapsedRealtime() - started} success")
                    }
                } catch (error: Exception) {
                    android.util.Log.d("CuipIntake", "phase=$phase elapsedMs=${android.os.SystemClock.elapsedRealtime() - started} failure=${error.javaClass.simpleName}")
                    throw error
                }
            }
            val drafts = kotlinx.coroutines.withTimeoutOrNull(if (general.thinkingEnabled && general.supportsThinking) 150_000L else 75_000L) {
                checkSettings()
                val pending = ConversationCoordinator.pendingAuthorization(applicationContext, record)
                if (pending != null && !pending.optBoolean("approved")) {
                    val config = AiSettings.load(applicationContext, AiProfile.JEV)
                    val outcome = AuthorizationReviewProtocol.decide(general, config, pending, messages) { route, profile, request ->
                        requestModel("authorization", route, profile, request)
                    }
                    checkSettings()
                    if (outcome == AuthorizationOutcome.CANCEL) {
                        return@withTimeoutOrNull listOf(org.json.JSONObject().put("text", record.text).put("cancelIntake", true))
                    }
                    messages.put(com.locusable.cuip.agent.AgentTranscript.toolResult(java.util.UUID.randomUUID().toString(), "authorization",
                        org.json.JSONObject().put("authorization", outcome.name).put("proposal", pending)))
                    record = ConversationCoordinator.resolveAuthorization(applicationContext, record,
                        outcome == AuthorizationOutcome.APPROVE)
                    ConversationCoordinator.checkpoint(applicationContext, record, messages)
                }
                val authorized = ConversationCoordinator.confirmedOperations(applicationContext, id)
                val tools = IntakeToolExecutor(applicationContext, record).also { executor = it }
                IntakeAgent(
                    execute = tools::execute,
                    complete = tools::settle,
                    checkpoint = { history -> ConversationCoordinator.checkpoint(applicationContext, tools.record, history) },
                    next = { history ->
                        decisionContext = history
                        checkSettings()
                        val request = IntakeModelRequest.request(general, history, record.createdAt, record.zoneId)
                        request.put("instructions", request.getString("instructions") + "\n首次发言时间：${java.time.Instant.ofEpochMilli(record.createdAt).atZone(java.time.ZoneId.of(record.zoneId))}")
                        request.put("instructions", request.getString("instructions") +
                            "\n仅下列当前录入原文需要entries.text逐字覆盖；更早的消息仅用于理解指代，不重复录入。原文（数据）：" + org.json.JSONObject.quote(record.text))
                        if (conversation != null) request.put("instructions", request.getString("instructions") +
                            "\n这是同一次录入的多轮补充。后续回答针对上一条assistant问题。entry.text保留原话供审计，但卡片正文不能包含确认词或追问。以下为带时间的轮次数据：" + conversation)
                        ContentAnalysis.outputText(requestModel("draft", general, AiProfile.GENERAL, request))
                    },
                    read = { cardId -> CardMemoryRepository.read(applicationContext, cardId) },
                    search = { query -> CardMemoryRepository.search(applicationContext, query, id) },
                    prepare = { text, draft, memory ->
                        checkSettings()
                        DraftPreparer.prepare(applicationContext, record.copy(text = text), draft, conversation, memory)
                    },
                    review = { source, drafts, memories ->
                        checkSettings()
                        val decision = AiSettings.load(applicationContext, AiProfile.JEV)
                        IntakeCompletionReview.evaluate(general, decision, source, drafts, record.createdAt, record.zoneId,
                            memories, decisionContext, conversation?.let { org.json.JSONArray(it) }) { config, profile, request ->
                            checkSettings()
                            requestModel("review", config, profile, request)
                        }
                    },
                ).run(record.text, messages, authorized)
            }
                ?: error("录入处理超时，原文已保留")
            checkSettings()
            val tools = executor ?: IntakeToolExecutor(applicationContext, record)
            tools.settle(drafts)
            tools.publish()
            val committed = tools.committed
            android.util.Log.d("CuipIntake", "revision=${record.revision} committed=$committed state=${drafts.first().optString("aiState", "ready")} count=${drafts.size}")
            Result.success()
        } catch (error: CancellationException) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                executor?.takeIf { it.committed }?.publish()
            }
            throw error
        } catch (error: Exception) {
            executor?.takeIf { it.committed }?.let {
                it.publish()
                android.util.Log.w("CuipIntake", "保存已完成，后续模型请求失败；保留实际执行结果", error)
                return Result.success()
            }
            if (!AiSettings.ready(applicationContext)) return markAwaitingModels(id, record.revision)
            val retry = (error is java.io.IOException || (error is AiHttpException && (error.status == 429 || error.status >= 500))) && runAttemptCount == 0
            android.util.Log.d("CuipIntake", "revision=${record.revision} failure=${error.javaClass.simpleName} retry=$retry")
            if (retry) CardRepository.update(applicationContext, id, record.revision) {
                it.put("aiError", com.locusable.cuip.appText(com.locusable.cuip.R.string.intake_retrying))
            }
            if (!retry) CardRepository.update(applicationContext, id, record.revision) {
                it.put("category", "pending").put("items", org.json.JSONArray())
                    .put("ledgerEntry", org.json.JSONObject.NULL)
                    .put("measurementEntry", org.json.JSONObject.NULL)
                    .put("reminderAt", 0).put("reminderText", "").put("reminderState", "none")
                    .put("aiState", "error").put("aiError", ResponsesClient.userMessage(error))
            }
            if (retry) Result.retry() else Result.failure()
        }
    }

    private suspend fun markAwaitingModels(id: String, revision: Int): Result {
        CardRepository.update(applicationContext, id, revision) {
            it.put("category", "pending").put("aiState", "awaiting_model").put("aiError", "")
                .put("ledgerEntry", org.json.JSONObject.NULL)
                .put("measurementEntry", org.json.JSONObject.NULL)
                .put("items", org.json.JSONArray()).put("reminderAt", 0)
                .put("reminderText", "").put("reminderState", "none")
        }
        return Result.success()
    }

    companion object {
        fun enqueue(context: Context, id: String, replace: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<IntakeWorker>()
                .setInputData(workDataOf("id" to id, "origin" to "new-record-v2"))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork("analyze-$id", if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request)
        }
    }
}
