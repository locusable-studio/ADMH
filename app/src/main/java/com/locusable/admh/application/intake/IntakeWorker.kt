package com.locusable.admh.application.intake

import android.content.Context
import androidx.work.*
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiHttpException
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.application.authorization.AuthorizationSkill
import com.locusable.admh.application.conversation.ChatAgent
import com.locusable.admh.application.conversation.ConversationCoordinator
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.memory.CardMemoryRepository
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.authorization.AuthorizationOutcome
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import com.locusable.admh.work.WorkQueue

class IntakeWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        if (!com.locusable.admh.data.AppStorage.available()) return Result.retry()
        if (inputData.getString("origin") != "new-record-v2") return Result.success()
        val id = inputData.getString("id") ?: return Result.failure()
        var record = CardRepository.get(applicationContext, id) ?: return Result.success()
        if (record.archived || record.aiState !in setOf("pending", "awaiting_model")) return Result.success()
        val ready = AiSettings.ready(applicationContext)
        if (record.aiState == "awaiting_model") {
            if (!ready) return Result.success()
            if (!CardRepository.update(applicationContext, id, record.revision) { it.put("aiState", "pending") })
                return Result.success()
            record = CardRepository.get(applicationContext, id) ?: return Result.success()
            if (record.archived || record.aiState != "pending") return Result.success()
        }
        if (!ready) return markAwaitingModels(id, record.revision)
        val network = applicationContext.getSystemService(android.net.ConnectivityManager::class.java)
        if (record.agentSessionId.isNotBlank() && network.getNetworkCapabilities(network.activeNetwork)
                ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) != true) {
            com.locusable.admh.data.session.SessionStore.finishInput(applicationContext, record,
                com.locusable.admh.appText(com.locusable.admh.R.string.chat_request_failed,
                    com.locusable.admh.appText(com.locusable.admh.R.string.network_error)))
            return Result.success()
        }
        var executor: IntakeToolExecutor? = null
        return try {
            val settingsRevision = AiSettings.changes.value
            val general = AiSettings.load(applicationContext)
            if (record.agentSessionId.isNotBlank()) {
                com.locusable.admh.application.conversation.ChatAgent(applicationContext, record, general).run()
                return Result.success()
            }
            val conversation = ConversationCoordinator.conversationContext(applicationContext, id)
            val messages = ConversationCoordinator.modelMessages(applicationContext, record)
            suspend fun checkSettings() {
                check(AiSettings.ready(applicationContext) && AiSettings.changes.value == settingsRevision) { "AI 配置已变更" }
            }
            suspend fun requestModel(phase: String, config: AiConfig, profile: AiProfile, request: org.json.JSONObject): String {
                val started = android.os.SystemClock.elapsedRealtime()
                android.util.Log.d("AdmhIntake", "phase=$phase started")
                return try {
                    ResponsesClient.request(config, profile, request).also {
                        android.util.Log.d("AdmhIntake", "phase=$phase elapsedMs=${android.os.SystemClock.elapsedRealtime() - started} success")
                    }
                } catch (error: Exception) {
                    android.util.Log.d("AdmhIntake", "phase=$phase elapsedMs=${android.os.SystemClock.elapsedRealtime() - started} failure=${error.javaClass.simpleName}")
                    throw error
                }
            }
            val drafts = kotlin.run {
                checkSettings()
                val pending = ConversationCoordinator.pendingAuthorization(applicationContext, record)
                if (pending != null && !pending.optBoolean("approved")) {
                    val outcome = AuthorizationSkill.decide(general, pending, messages) { route, profile, request ->
                        requestModel("authorization", route, profile, request)
                    }
                    checkSettings()
                    if (outcome == AuthorizationOutcome.CANCEL) {
                        return@run listOf(org.json.JSONObject().put("text", record.text).put("cancelIntake", true))
                    }
                    messages.put(com.locusable.admh.agent.AgentTranscript.toolResult(java.util.UUID.randomUUID().toString(), "authorization",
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
                        checkSettings()
                        val request = IntakeModelRequest.request(general, history, record.createdAt, record.zoneId)
                        request.put("instructions", request.getString("instructions") + "\n首次发言时间：${java.time.Instant.ofEpochMilli(record.createdAt).atZone(java.time.ZoneId.of(record.zoneId))}")
                        request.put("instructions", request.getString("instructions") +
                            "\n以下为本次任务的原始用户证据，包含补充与纠正，不要求全部写进卡片；按语义选择entry.evidence，排除已放弃目标与对话控制。原文（数据）：" + org.json.JSONObject.quote(record.text))
                        if (conversation != null) request.put("instructions", request.getString("instructions") +
                            "\n这是同一次录入的多轮补充。后续回答针对上一条assistant问题。每轮保留独立角色和时间；结合最新纠正形成当前目标，不把确认词或追问当正文。以下为带时间的轮次数据：" + conversation)
                        com.locusable.admh.ai.ResponsesOutput.readCommand(requestModel("draft", general, AiProfile.GENERAL, request))
                    },
                    read = { cardId -> CardMemoryRepository.read(applicationContext, cardId) },
                    search = { query -> CardMemoryRepository.search(applicationContext, query, id) },
                    prepare = { text, draft, memory ->
                        checkSettings()
                        DraftPreparer.prepare(applicationContext, record.copy(text = text), draft, conversation, memory)
                    },
                ).run(record.text, messages, authorized)
            }
            checkSettings()
            val tools = executor ?: IntakeToolExecutor(applicationContext, record)
            tools.settle(drafts)
            tools.publish()
            val committed = tools.committed
            android.util.Log.d("AdmhIntake", "revision=${record.revision} committed=$committed state=${drafts.first().optString("aiState", "ready")} count=${drafts.size}")
            Result.success()
        } catch (error: CancellationException) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                executor?.takeIf { it.committed }?.publish()
            }
            throw error
        } catch (error: com.locusable.admh.agent.AgentPausedException) {
            return Result.retry()
        } catch (error: Exception) {
            executor?.takeIf { it.committed }?.let {
                it.publish()
                android.util.Log.w("AdmhIntake", "保存已完成，后续模型请求失败；保留实际执行结果", error)
                return Result.success()
            }
            if (!AiSettings.ready(applicationContext)) return markAwaitingModels(id, record.revision)
            val retry = (error is java.io.IOException || (error is AiHttpException && (error.status == 429 || error.status >= 500))) && runAttemptCount == 0
            android.util.Log.d("AdmhIntake", "revision=${record.revision} failure=${error.javaClass.simpleName} retry=$retry")
            if (retry) CardRepository.update(applicationContext, id, record.revision) {
                it.put("aiError", com.locusable.admh.appText(com.locusable.admh.R.string.intake_retrying))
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
        val source = CardRepository.get(applicationContext, id) ?: return Result.success()
        if (source.revision != revision) return Result.success()
        if (source.agentSessionId.isNotBlank()) {
            com.locusable.admh.data.session.SessionStore.finishInput(applicationContext, source,
                com.locusable.admh.appText(com.locusable.admh.R.string.chat_ai_setup_required))
            return Result.success()
        }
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
        internal suspend fun recover(context: Context, modelReady: Boolean) {
            CardRepository.list(context).forEach { record ->
                if (record.archived) return@forEach
                val runnable = when (record.aiState) {
                    "pending" -> modelReady || record.agentSessionId.isNotBlank()
                    "awaiting_model" -> modelReady
                    else -> false
                }
                if (runnable) enqueue(context, record.id)
            }
        }
        fun enqueue(context: Context, id: String, replace: Boolean = false) {
            WorkQueue.enqueue<IntakeWorker>(
                context, "analyze-$id",
                if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                data = workDataOf("id" to id, "origin" to "new-record-v2"),
            )
        }
    }
}
