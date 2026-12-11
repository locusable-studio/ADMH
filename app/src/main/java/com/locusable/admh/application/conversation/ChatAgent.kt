package com.locusable.admh.application.conversation

import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.application.agent.SessionCompaction
import com.locusable.admh.application.agent.SkillTool

import android.content.Context
import com.locusable.admh.agent.AcceptedStep
import com.locusable.admh.agent.AgentLoop
import com.locusable.admh.agent.AgentTranscript
import com.locusable.admh.agent.ContextTokens
import com.locusable.admh.agent.RunState
import com.locusable.admh.agent.SessionJournal
import com.locusable.admh.tools.ToolCall
import com.locusable.admh.tools.toolFailure
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.ai.AiHttpException
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.ai.ResponsesOutput
import com.locusable.admh.ai.ResponsesCompatibility
import com.locusable.admh.data.settings.AgentExecutionPreferences
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.application.card.CardQueryMetadata
import com.locusable.admh.application.card.CardWorkspace
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.index.ContentVectors
import com.locusable.admh.data.memory.CardMemoryRepository
import com.locusable.admh.application.memory.MemoryContextTools
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.application.memory.MemoryTopicTools
import com.locusable.admh.application.memory.TopicSearchPage
import com.locusable.admh.data.memory.TopicVectors
import com.locusable.admh.data.memory.MemoryVectors
import com.locusable.admh.data.session.AgentRun
import com.locusable.admh.data.session.ConversationVectors
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.session.ToolResult
import com.locusable.admh.domain.authorization.AuthorizationOutcome
import com.locusable.admh.domain.authorization.ConfirmationSession
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.conversation.ConversationToolStep
import com.locusable.admh.domain.query.QueryWindow
import com.locusable.admh.reminders.ReminderManager
import com.locusable.admh.tools.ToolsService
import com.locusable.admh.tools.ToolStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal class ChatAgent(
    private val context: Context,
    private val source: CardRecord,
    private val config: AiConfig,
    private val request: (suspend (AiConfig, AiProfile, JSONObject) -> String)? = null,
    private val ready: suspend () -> Boolean = { AiSettings.ready(context) },
    private val requestStreaming: (suspend (AiConfig, AiProfile, JSONObject, ((JSONObject) -> Unit)?, (String) -> Unit) -> String)? = null,
) : SessionJournal<JSONObject, ToolCall> {
    companion object {
        private const val REASONING_PREVIEW_LIMIT = 12_000
        private val sessions = Array(32) { Mutex() }
        private val active = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, Job>()

        suspend fun stop(context: Context, sessionIds: Set<String>) {
            val jobs = sessionIds.mapNotNull { active[context.filesDir.absolutePath to it] }
            jobs.forEach { it.cancel() }
            jobs.forEach { it.join() }
        }
    }
    private lateinit var run: AgentRun
    private val queryZone = java.time.ZoneId.systemDefault().id
    private var turnAt = source.createdAt
    private var currentWindow: QueryWindow? = null
    private var previousWindow: QueryWindow? = null
    private var stream: ChatPreview.Stream? = null
    private var reasoningSummary = ""
    private var toolExecutions = 0
    private var lastRecall: Pair<List<Any>, String>? = null
    private var continuationSources = emptyList<ConversationRecall.Source>()
    private val toolSteps = mutableListOf<ConversationToolStep>()
    private val loadedSkills = linkedMapOf<String, JSONObject>()
    private var reasoningUnsupported = false
    private val workspace = CardWorkspace(context)
    private val settingsRevision = AiSettings.changes.value
    private val tools = ToolsService<RunState>().apply {
        registerAll(ChatAgentProtocol.tools(), this@ChatAgent::executeRegistered)
    }

    suspend fun run(): RunState {
        val key = context.filesDir.absolutePath to source.agentSessionId
        return sessions[key.hashCode().ushr(1) % sessions.size].withLock {
            try {
                coroutineScope {
                    active[key] = currentCoroutineContext().job
                    try {
                        runLocked()
                    } catch (error: CancellationException) {
                        withContext(NonCancellable) {
                            try { pause(appText(R.string.chat_interrupted)) }
                            catch (checkpointError: Exception) { error.addSuppressed(checkpointError) }
                        }
                        throw error
                    }
                }
            } finally {
                active.remove(key)
            }
        }
    }

    private suspend fun runLocked(): RunState {
        run = SessionStore.attach(context, source)
        return try {
                val timing = SessionStore.locked(context) { db ->
                    val start = SessionStore.modelStartLocked(db, run)
                    loadedSkills.clear()
                    for (index in 0 until start.skills.length()) rememberLoadedSkill(start.skills.getJSONObject(index))
                    toolExecutions = ChatTurnBudget.usage(start.turn).executions
                    QueryWindow.history(start.turn, source.createdAt, start.previousWindow)
                }
                turnAt = timing.first
                currentWindow = timing.second
                previousWindow = timing.third
                val authorizationState = resolveProposal()
                if (authorizationState != RunState.RUNNING) return authorizationState
                var compactMode: Boolean? = null
                var recentHistory = emptyList<JSONObject>()
                var historyCheckpoint: JSONObject? = null
                AgentLoop.create(this@ChatAgent, next = { history ->
                    checkSettings()
                    val task = SessionStore.modelTask(context, run)
                    val historyTailIsTool = (history.length() - 1 downTo 0).asSequence().map(history::getJSONObject)
                        .map { it.optString("role") }.firstOrNull { it.isNotBlank() } == "tool"
                    val queryContext = JSONObject().put("default", QueryWindow.default(turnAt, queryZone).json())
                        .put("current", currentWindow?.json() ?: JSONObject.NULL)
                        .put("previous", previousWindow?.json() ?: JSONObject.NULL)
                    val usage = ChatTurnBudget.usage(history)
                    toolExecutions = usage.executions
                    val finalAnswer = usage.exhausted
                    val recallAnswer = !finalAnswer && (ChatToolPolicy.recallNeedsAnswer(history) || ChatToolPolicy.searchNeedsAnswer(history))
                    val evidence = ChatAgentProtocol.readEvidence(history, finishing = finalAnswer || recallAnswer)
                    val automatic = AgentExecutionPreferences.isAutomatic(context)
                    val advertisedTools = tools.schemas { ChatToolPolicy.permits(it) && (!automatic || it != "ask_user") }
                    fun buildRequest(messages: JSONArray, activePreferenceAfter: Long? = evidence.userPosition) = ChatAgentProtocol.request(config,
                        messages, turnAt, queryZone, queryContext = queryContext,
                        advertisedTools = advertisedTools, finalAnswer = finalAnswer, automatic = automatic,
                        dangerousOperations = AgentExecutionPreferences.allowsDangerousOperations(context),
                        activePreferenceAfter = activePreferenceAfter, task = task, recallAnswer = recallAnswer,
                        loadedSkills = loadedSkills.keys).put("_usage_purpose",
                            if (historyTailIsTool) "conversation_tool_step" else "conversation")
                    val build = { messages: JSONArray -> buildRequest(ChatAgentProtocol.preserveReadEvidence(messages, evidence)) }
                    val summarize: suspend (JSONObject) -> String = { body ->
                        previewStream().setCompactingHistory(true)
                        request?.let {
                            ResponsesClient.serializeRequest(body, streaming = false, window = ContextTokens.CHAT_CONTEXT_WINDOW)
                            it(config, AiProfile.GENERAL, body)
                        } ?: ResponsesClient.requestChat(config, AiProfile.GENERAL, body)
                    }
                    var requestContext: JSONObject? = null
                    var compactAttempt: Pair<ChatAgentProtocol.Continuation, Boolean>? = null
                    val continuationBase by lazy { buildRequest(JSONArray()) }
                    var normalJournal: SessionCompaction.Journal? = null
                    var continuationHistory: JSONArray? = null
                    suspend fun continuation(minimal: Boolean): JSONObject {
                        val recent = continuationHistory ?: SessionStore.modelLog(context, run, wholeTask = true).let { taskHistory ->
                            normalJournal?.let { journal ->
                                val historical = journal.nodes.takeWhile { it.position != journal.activeStart }
                                recentHistory = historical.filterNot { it.replacement }.map { it.message }
                                historyCheckpoint = historical.lastOrNull { it.dialogueCheckpoint }
                                    ?.let(SessionCompaction::continuationCheckpoint)
                            }
                            JSONArray(recentHistory + List(taskHistory.length(), taskHistory::getJSONObject))
                        }.also { continuationHistory = it }
                        return ChatAgentProtocol.continuation(recent, continuationBase, minimal, loadedSkills, evidence, historyCheckpoint)
                            .also { compactAttempt = it to minimal }.body
                    }
                    suspend fun decide(body: JSONObject): String {
                        stream?.setCompactingHistory(false)
                        // Keep the request-side facts with the accepted decision; never persist credentials.
                        requestContext = JSONObject().put("version", 2).put("model", config.model.trim())
                            .put("route", ResponsesCompatibility(config).route).put("instructions", body.getString("instructions"))
                            .put("tools", JSONArray(body.getJSONArray("tools").toString()))
                            .put("finalAnswer", finalAnswer)
                            .put("queryContext", queryContext).put("turnAt", turnAt).put("zone", queryZone)
                            .put("task", JSONObject(task.toString()))
                            .put("max_output_tokens", body.getInt("max_output_tokens"))
                        return requestWithOptionalReasoning(body).also {
                            val accepted = compactAttempt?.takeIf { it.first.body === body }
                            compactMode = accepted?.second
                            continuationSources = accepted?.first?.sources.orEmpty()
                        }
                    }
                    try {
                        val mode = compactMode
                        val response = if (mode == null) {
                            val modelContext = SessionStore.modelContext(context, run)
                            val entries = modelContext.entries.map { (index, event, checkpoint) ->
                                SessionCompaction.projectedNode(index, event, checkpoint)
                            }
                            val journal = SessionCompaction.Journal(entries, modelContext.size, modelContext.lastEnd,
                                original = { SessionStore.originalEvent(context, run, it) }, activeStart = modelContext.activeStart)
                            normalJournal = journal
                            SessionCompaction.complete(journal, build, { events ->
                                SessionStore.appendCompaction(context, run, journal.size, events)
                            }, summarize, canPruneRead = ChatToolPolicy::isReadResult,
                                compactionRequest = { buildRequest(it, null) }, continuation = ::continuation, call = ::decide)
                        } else {
                            // Stay on a smaller projection for subsequent decisions in this turn.
                            try { decide(continuation(mode)) }
                            catch (error: Exception) {
                                if (mode || !SessionCompaction.isContextLimit(error)) throw error
                                decide(continuation(true))
                            }
                        }
                        val acceptedContext = checkNotNull(requestContext)
                        val hasTools = acceptedContext.getJSONArray("tools").length() > 0
                        ChatAgentProtocol.decode(response, finalAnswer, allowTools = hasTools).also { turn ->
                            if (recallAnswer && turn.optString("endReason") == "max_output_tokens") {
                                turn.put("endReason", "recall_loop")
                            }
                            turn.put("requestContext", acceptedContext)
                            if (request != null) {
                                reasoningSummary = joinReasoning(ResponsesOutput.reasoningSummary(turn.getJSONArray("items")))
                            }
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        if (recallAnswer) ChatAgentProtocol.evidenceAnswer()
                        else {
                            if (!finalAnswer || SessionCompaction.isContextLimit(error)) throw error
                            ChatAgentProtocol.budgetPause()
                        }
                    } finally {
                        stream?.setCompactingHistory(false)
                    }
                }, stepLimit = ChatTurnBudget.LOOP_STEP_LIMIT).run()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            withContext(NonCancellable) {
                val contextLimit = SessionCompaction.isContextLimit(error)
                val statusReason = when {
                    contextLimit -> "context_limit"
                    !ready() -> appText(R.string.chat_ai_setup_required)
                    else -> appText(R.string.chat_request_failed, ResponsesClient.userMessage(error))
                }
                SessionStore.fail(context, run, statusReason, reasoningSummary, retryable = !contextLimit)
            }
        } finally {
            stream?.close()
            stream = null
        }
    }

    private fun joinReasoning(text: String): String =
        listOf(reasoningSummary, text).filter(String::isNotBlank).joinToString("\n\n").take(REASONING_PREVIEW_LIMIT)

    private suspend fun requestWithOptionalReasoning(body: JSONObject): String {
        suspend fun complete(payload: JSONObject): String {
            return request?.let {
                ResponsesClient.serializeRequest(payload, streaming = false, window = ContextTokens.CHAT_CONTEXT_WINDOW)
                it(config, AiProfile.GENERAL, payload)
            } ?: requestWithPreview(payload)
        }
        if (reasoningUnsupported || !body.has("include")) return complete(body)
        val withSummary = JSONObject(body.toString()).put("reasoning", JSONObject().put("summary", "auto"))
        return try {
            complete(withSummary)
        } catch (error: AiHttpException) {
            if (error.status != 400 || error.code == "context_length_exceeded") throw error
            complete(body).also { reasoningUnsupported = true }
        }
    }

    private suspend fun requestWithPreview(body: JSONObject): String {
        val currentStream = previewStream()
        val preview = StringBuilder()
        val summaryParts = linkedMapOf<Pair<Int, Int>, StringBuilder>()
        var summaryBudget = REASONING_PREVIEW_LIMIT - reasoningSummary.length - if (reasoningSummary.isEmpty()) 0 else 2
        fun streamedSummary() = summaryParts.values.joinToString("\n\n").trim()
        var lastPreviewAt = -1L
        fun publish() {
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastPreviewAt < 0 || now - lastPreviewAt >= 33) {
                lastPreviewAt = now
                currentStream.publish(preview.toString(), joinReasoning(streamedSummary()), toolSteps.toList())
            }
        }
        val onReasoning: (JSONObject) -> Unit = { event ->
            val delta = event.getString("delta")
            val key = event.optInt("output_index") to event.optInt("summary_index", event.optInt("content_index"))
            val separator = if (key !in summaryParts && summaryParts.isNotEmpty()) 2 else 0
            val length = minOf(delta.length, summaryBudget - separator)
            if (length > 0) {
                summaryParts.getOrPut(key, ::StringBuilder).append(delta, 0, length)
                summaryBudget -= length + separator
                publish()
            }
        }
        val onText: (String) -> Unit = { delta ->
            preview.append(delta)
            publish()
        }
        val response = requestStreaming?.let {
            ResponsesClient.serializeRequest(body, streaming = true, window = ContextTokens.CHAT_CONTEXT_WINDOW)
            it(config, AiProfile.GENERAL, body, onReasoning, onText)
        } ?: ResponsesClient.requestStreaming(config, AiProfile.GENERAL, body, onReasoning, ContextTokens.CHAT_CONTEXT_WINDOW, onText)
        val completed = ResponsesOutput.reasoningSummary(JSONObject(response).getJSONArray("output"))
        reasoningSummary = joinReasoning(completed.ifBlank { streamedSummary() })
        currentStream.publish(preview.toString(), reasoningSummary, toolSteps.toList())
        return response
    }

    private fun previewStream() =
        stream ?: ChatPreview.start(context, source.id, source.revision, reasoningSummary).also { stream = it }

    private suspend fun checkSettings() {
        currentCoroutineContext().ensureActive()
        check(AiSettings.changes.value == settingsRevision && ready()) { "AI配置已变更，请继续以使用新配置" }
    }

    override suspend fun context(): JSONArray = SessionStore.modelLog(context, run)
    override suspend fun pending(): ToolCall? = SessionStore.pending(context, run)
    override suspend fun accept(turn: JSONObject): AcceptedStep<ToolCall> {
        turn.put("responseRoute", ResponsesCompatibility(config).route)
        val reason = turn.optString("endReason")
        if (reason.isEmpty()) return AcceptedStep.Execute(SessionStore.accept(context, run, turn))
        return AcceptedStep.Ended(SessionStore.settleResponse(context, run, turn, reasoningSummary))
    }
    override suspend fun pause(reason: String) = SessionStore.pause(context, source, appText(R.string.chat_interrupted), reasoningSummary)

    private fun automaticClarificationStop() = ToolResult(
        JSONObject().put("status", "cancelled").put("reason", "missing_information"),
        RunState.CANCELLED, statusReason = "missing_information", reasoningSummary = reasoningSummary)

    override suspend fun execute(call: ToolCall): RunState {
        val advertised = SessionStore.toolStep(context, run, call) ?: return RunState.RUNNING
        if (call.name != "recall_conversation") lastRecall = null
        if (call.name == "ask_user" && AgentExecutionPreferences.isAutomatic(context)) {
            return SessionStore.execute(context, run, call) { _, _ ->
                if (AgentExecutionPreferences.isAutomatic(context)) automaticClarificationStop()
                else ToolResult(JSONObject().put("status", "denied").put("reason", "execution_mode_changed"))
            }.state
        }
        if (call.name !in setOf("finish", "cancel_task", "pause_for_budget") && toolExecutions++ >= ChatTurnBudget.TOOL_EXECUTIONS)
            return SessionStore.execute(context, run, call) { _, _ ->
                ToolResult(JSONObject().put("status", "denied").put("reason", "tool_limit"))
            }.state
        if (!ChatToolPolicy.permits(call.name)) return SessionStore.execute(context, run, call) { _, _ ->
            ToolResult(JSONObject().put("status", "denied").put("reason", "unavailable").put("message", "当前工具不可用"))
        }.state
        return try { tools.execute(call, ToolStep(advertised)) }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            SessionStore.execute(context, run, call) { _, _ -> ToolResult(toolFailure(error)) }.state
        }
    }

    private fun rememberLoadedSkill(receipt: JSONObject) {
        val output = JSONObject(receipt.getString("content"))
        if (output.opt("content") is String) loadedSkills.putIfAbsent(output.getString("name"), receipt)
    }

    private suspend fun authorizeAppend(call: ToolCall): CardWorkspace.NoteAppend? {
        if (call.name != "apply_changes" || !AgentExecutionPreferences.isAutomatic(context)) return null
        val (append, body) = SessionStore.locked(context) { db ->
            val active = SessionStore.requireActiveLocked(context, db, run)
            val candidate = workspace.automaticAppendCandidate(db, active, call) ?: return@locked null
            ChatToolPolicy.appendAuthorizationRequest(db, active, config.model.trim(), candidate)?.let { candidate to it }
        } ?: return null
        val allowed = try {
            val response = request?.invoke(config, AiProfile.GENERAL, body)
                ?: ResponsesClient.request(config, AiProfile.GENERAL, body)
            val turn = ResponsesOutput.readTurn(response)
            turn.calls.isEmpty() && ResponsesOutput.messageText(turn.items).trim() == "ALLOW"
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }
        if (!allowed) return null
        checkSettings()
        return append
    }

    private suspend fun executeRegistered(call: ToolCall): RunState {
        checkSettings()
        if (call.name == "skill") {
            val name = call.arguments.getString("name")
            loadedSkills[name]?.let { previous ->
                return SessionStore.execute(context, run, call) { _, _ ->
                    ToolResult(JSONObject().put("status", "already_loaded").put("name", name)
                        .put("previous_call_id", previous.getString("callId")))
                }.state
            }
        }
        val step = if (call.name in setOf("finish", "cancel_task", "update_task", "pause_for_budget")) null else {
            val detailField = when (call.name) {
                "skill" -> "name"
                "rename_topic" -> "title"
                else -> "query"
            }
            ConversationToolStep(call.name, call.arguments.optString(detailField).trim().take(120),
                reasoningOffset = reasoningSummary.length, callId = call.id)
        }
        val displayStep = step?.let { shown -> { output: JSONObject -> completeToolStep(shown, output) } }
        var recallPage: List<Any>? = null
        val sourceListing = call.name == "recall_conversation" && call.arguments.has("evidence_offset")
        val exactRecall = call.name == "recall_conversation" && call.arguments.optLong("event_position") > 0
        val result = try {
            val queryWindow = if (call.name in QueryWindow.searchTools && !exactRecall && !sourceListing)
                QueryWindow.resolve(call.arguments, turnAt, queryZone, currentWindow, previousWindow)
                else currentWindow ?: QueryWindow.default(turnAt, queryZone)
            val orderedQuery = com.locusable.admh.application.memory.OrderedSearch.requested(call.arguments)
            val topicPage = if (call.name == "search_topics" && !orderedQuery) TopicSearchPage(call.arguments.getString("query").trim(),
                queryWindow) else null
            val reused = topicPage?.let { page ->
                SessionStore.executeIf(context, run, call, displayStep = displayStep) { db, active ->
                    SessionStore.reusableReadLocked(db, active, call.name, page.reuseKey(db, active.inputCount))?.let {
                        ToolResult(it.put("query_range", queryWindow.json()))
                    }
                }
            }
            if (reused != null) {
                currentWindow = queryWindow
                publishToolResult(step, reused.output)
                return reused.state
            }
            if (step != null) previewStream().publish("", reasoningSummary, toolSteps + step)
            recallPage = if (call.name == "recall_conversation") ConversationRecall.pageKey(call.arguments, queryWindow) else null
            val duplicateRecall = lastRecall?.takeIf { it.first == recallPage }?.second
            val prepared = workspace.prepare(call, run)
            val authorizedAppend = authorizeAppend(call)
            val memorySearch = if (call.name == "search_memory") {
                val args = call.arguments
                val query = args.getString("query").trim()
                if (args.has("position") || args.has("order") || args.has("page_size") || args.has("source_offset") || args.has("source_anchor") || args.has("query_anchor")) {
                    fun safeInt(name: String, default: Int): Int {
                        val value = args.optLong(name, default.toLong())
                        return if (value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) value.toInt() else -1
                    }
                    MemoryContextTools.ordinal(context, queryWindow, safeInt("position", 1),
                        args.optString("order", "asc"), query, args.optString("speaker"), safeInt("source_offset", 0),
                        args.optString("source_anchor"), safeInt("page_size", 1), args.optString("query_anchor"))
                } else {
                    val matches = MemoryVectors.search(context, query, queryWindow.after, queryWindow.before,
                        limit = MemoryContextTools.SEARCH_LIMIT + 1, speaker = args.optString("speaker"))
                    MemoryContextTools.searchCandidates(matches, query, queryWindow)
                }
            } else null
            val queryVector = when {
                topicPage != null -> ConversationVectors.embedQuery(context, JSONObject().put("query", topicPage.query))
                call.name == "recall_conversation" && duplicateRecall == null && !exactRecall && !sourceListing ->
                    ConversationVectors.embedQuery(context, call.arguments)
                else -> null
            }
            val search = if (call.name == "search_notes") {
                if (orderedQuery) orderedNotes(call.arguments, queryWindow) else search(call.arguments, queryWindow)
            } else null
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                SessionStore.execute(context, run, call, displayStep = displayStep) { db, active ->
                    when (call.name) {
                        "read_long_term_memory" -> {
                            val memory = ConversationMemory.read(context)
                            ToolResult(JSONObject().put("text", memory.text).put("revision", memory.revision))
                        }
                        "search_vocabulary" -> VocabularyTools(context).search(call.arguments)
                        "change_vocabulary" -> VocabularyTools(context).change(db, active, call)
                        "remember_preference" -> {
                            val revision = call.arguments.getLong("revision")
                            val memory = call.arguments.getString("text")
                            val evidence = call.arguments.getString("evidence").trim()
                            val read = db.rawQuery("""
                                SELECT result FROM harness_call
                                WHERE run_id = ? AND name = 'read_long_term_memory' AND result IS NOT NULL
                            """.trimIndent(), arrayOf(active.id)).use { cursor ->
                                generateSequence { if (cursor.moveToNext()) JSONObject(cursor.getString(0)) else null }
                                    .any { it.optLong("revision", -1) == revision }
                            }
                            require(read) { "请先调用 read_long_term_memory 读取最新版本" }
                            require(ChatToolPolicy.matchesPreferenceEvidence(db, active.sessionId, active.id, evidence)) {
                                "evidence 必须逐字匹配本轮用户发言，引用明确要求保存或更新偏好的原话。"
                            }
                            require(ConversationMemory.fits(memory)) { "用户偏好全文不能超过500字，请压缩后重试" }
                            val previous = ConversationMemory.read(context)
                            when {
                                previous.revision != revision -> preferenceResult(saved = false)
                                previous.text == memory -> preferenceResult(saved = true)
                                memory.isBlank() && !AgentExecutionPreferences.allowsDangerousOperations(context) ->
                                    ChatToolPolicy.dangerousOperationDenied()
                                else -> {
                                    val plan = JSONObject().put("revision", revision).put("preference_text", memory)
                                    if (AgentExecutionPreferences.isAutomatic(context)) {
                                        return@execute if (memory.isNotBlank()) applyPreference(plan)
                                            else ChatToolPolicy.unverifiedWriteDenied()
                                    }
                                    val change = if (memory.isBlank()) appText(R.string.approval_clear_preferences)
                                        else appText(R.string.approval_replace_preferences, memory)
                                    SessionStore.proposeLocked(context, db, active, call, plan, listOf(change))
                                }
                            }
                        }
                        "skill" -> ToolResult(SkillTool.load(ChatAgentProtocol.skills, call.arguments))
                        "search_topics" -> {
                            if (orderedQuery) return@execute ToolResult(MemoryTopicTools.ordered(db, call.arguments, queryWindow))
                            val page = checkNotNull(topicPage)
                            val output = MemoryTopicTools.candidates(db, page, queryVector)
                            val stable = page.query.isEmpty() || queryVector != null ||
                                !TopicVectors.hasCandidates(db, page.range.after, page.range.before)
                            ToolResult(output, reuseKey = if (stable) page.reuseKey(db, active.inputCount) else null)
                        }
                        "read_topic" -> ToolResult(MemoryTopicTools.read(db, call.arguments.getString("id")))
                        "rename_topic", "update_topic_summary", "dissolve_topic" -> workspace.changeTopic(db, active, call)
                        "memory_overview" -> {
                            val args = call.arguments
                            ToolResult(com.locusable.admh.application.memory.MemoryContextTools.overview(db,
                                queryWindow.after, queryWindow.before,
                                args.optInt("offset", 0), queryZone))
                        }
                        "search_memory" -> ToolResult(checkNotNull(memorySearch))
                        "read_memory" -> {
                            val args = call.arguments
                            val memory = checkNotNull(com.locusable.admh.data.memory.MemoryStore.read(db, args.getString("id"))) { "记忆片段不存在" }
                            val requested = args.optInt("character_offset", 0)
                            require(requested in 0..memory.text.length)
                            val offset = if (requested in 1 until memory.text.length && memory.text[requested].isLowSurrogate())
                                requested - 1 else requested
                            val bound = minOf(memory.text.length.toLong(), offset.toLong() + 6000).toInt()
                            val end = if (bound < memory.text.length && memory.text[bound].isLowSurrogate()) bound - 1 else bound
                            val ranges = db.rawQuery("SELECT ranges FROM harness_read WHERE run_id = ? AND note_id = ? AND revision = 0", arrayOf(active.id, "memory:${memory.id}")).use {
                                if (it.moveToFirst()) JSONArray(it.getString(0)) else JSONArray()
                            }.put(JSONArray(listOf(offset, end)))
                            db.execSQL("INSERT OR REPLACE INTO harness_read(run_id, note_id, revision, ranges) VALUES (?, ?, 0, ?)", arrayOf(active.id, "memory:${memory.id}", ranges.toString()))
                            ToolResult(memory.json().put("status", "ok").put("text", memory.text.substring(offset, end))
                                .put("excerpt_start", offset).put("excerpt_end", end)
                                .put("truncated", offset > 0 || end < memory.text.length))
                        }
                        "search_notes" -> ToolResult(checkNotNull(search))
                        "read_note" -> workspace.read(db, active, call.arguments)
                        "apply_changes" -> workspace.apply(db, active, call, workspace.plan(db, active, call, prepared),
                            authorizedAppend = authorizedAppend)
                        "set_reminder" -> workspace.setReminder(db, active, call)
                        "undo_changes" -> workspace.apply(db, active, call, workspace.undoPlan(db, active, call.arguments.getString("change_id")))
                        "list_changes" -> {
                            val offset = call.arguments.optInt("offset", 0)
                            require(offset in 0..100_000)
                            val limit = ChatTurnBudget.PAGE_SIZE
                            val changes = JSONArray()
                            db.rawQuery("SELECT id, run_id, snapshots, created_at, undone FROM harness_change WHERE created_at>=? AND created_at<? ORDER BY created_at DESC, rowid DESC LIMIT ? OFFSET ?", arrayOf(queryWindow.after.toString(), queryWindow.before.toString(), (limit + 1).toString(), offset.toString())).use { cursor ->
                                while (cursor.moveToNext()) {
                                    val notes = JSONArray()
                                    val topics = JSONArray()
                                    val snapshots = JSONArray(cursor.getString(2))
                                    for (index in 0 until snapshots.length()) {
                                        val snapshot = snapshots.getJSONObject(index)
                                        if (snapshot.optString("kind") == "topic") {
                                            topics.put(JSONObject().put("topic_id", snapshot.getString("id"))
                                                .put("description", com.locusable.admh.data.memory.TopicChanges.description(snapshot)))
                                        } else {
                                            notes.put(JSONObject().put("source_id", snapshot.getString("id"))
                                                .put("content", snapshot.getJSONObject("after").optString("text").take(200)))
                                        }
                                    }
                                    changes.put(JSONObject().put("change_id", cursor.getString(0)).put("run_id", cursor.getString(1))
                                        .put("notes", notes).put("topics", topics).put("at", cursor.getLong(3)).put("undone", cursor.getInt(4) != 0))
                                }
                            }
                            val more = changes.length() > limit
                            if (more) changes.remove(limit)
                            ToolResult(JSONObject().put("status", "ok").put("changes", changes).put("has_more", more).put("next_offset", offset + changes.length()))
                        }
                        "recall_conversation" -> ToolResult(when {
                            duplicateRecall != null -> JSONObject().put("status", "denied").put("reason", "duplicate_recall")
                                .put("previous_call_id", duplicateRecall)
                                .put("message", "这一页已经查询过。查看已有结果；有下一页时按 next_offset 或 next_evidence_offset 继续，否则换一个来源或回答。")
                            sourceListing -> {
                                require(!exactRecall && call.arguments.optString("query").isBlank())
                                ConversationRecall.sourcePage(continuationSources, call.arguments.getInt("evidence_offset"))
                            }
                            else -> {
                                val position = call.arguments.optLong("event_position")
                                val committedRun = active.id.takeIf { continuationSources.any { it.position == position && it.committed } }
                                ConversationRecall.query(db, active.sessionId, call.arguments, queryWindow, queryVector, committedRun)
                            }
                        })
                        "update_task" -> {
                            require(call.arguments.toString().length <= 8000)
                            db.execSQL("UPDATE harness_run SET task = ?, updated_at = ? WHERE id = ?", arrayOf(call.arguments.toString(), System.currentTimeMillis(), active.id))
                            ToolResult(JSONObject().put("status", "ok").put("task", call.arguments))
                        }
                        "ask_user" -> {
                            if (AgentExecutionPreferences.isAutomatic(context)) return@execute automaticClarificationStop()
                            val batch = call.arguments.optJSONArray("questions")
                            if (batch != null) {
                                require(!call.arguments.has("question") && !call.arguments.has("options"))
                                for (index in 0 until batch.length()) {
                                    val question = batch.getJSONObject(index)
                                    require(question.getString("question").isNotBlank())
                                    val options = question.optJSONArray("options")
                                    require(!question.optBoolean("multiple") || options != null)
                                    if (options != null) {
                                        val labels = List(options.length()) { options.getString(it).trim() }
                                        require(labels.all { com.locusable.admh.domain.text.hasTranscriptContent(it) } && labels.distinct().size == labels.size)
                                        question.put("options", JSONArray(labels))
                                    }
                                }
                                ToolResult(JSONObject().put("status", "awaiting_user"), RunState.WAITING_USER, questions = batch)
                            } else {
                                val question = call.arguments.getString("question").trim()
                                require(question.isNotBlank() && question.length <= 4000)
                                val options = call.arguments.optJSONArray("options")?.let { values ->
                                    List(values.length()) { values.getString(it).trim() }
                                }.orEmpty()
                                require(options.all { com.locusable.admh.domain.text.hasTranscriptContent(it) } && options.distinct().size == options.size) {
                                    "澄清选项必须有可发送的内容且互不重复"
                                }
                                ToolResult(JSONObject().put("status", "awaiting_user"), RunState.WAITING_USER,
                                    clarificationOptions = options, reply = question)
                            }
                        }
                        "finish", "cancel_task", "pause_for_budget" -> {
                            require(active.proposal == null) { "仍有未解决授权提案，请先等待用户处理" }
                            val reply = call.arguments.getString("message").trim()
                            require(reply.isNotBlank() && reply.length <= 12_000)
                            val outstanding = db.rawQuery("SELECT count(*) FROM harness_call WHERE run_id = ? AND call_id <> ? AND result IS NULL", arrayOf(active.id, call.id)).use { it.moveToFirst(); it.getInt(0) }
                            require(outstanding == 0) { "还有未执行工具，不能提前结束" }
                            when (call.name) {
                                "pause_for_budget" -> if (AgentExecutionPreferences.isAutomatic(context)) {
                                    ToolResult(JSONObject().put("status", "cancelled").put("reason", "tool_limit"),
                                        RunState.CANCELLED, reply = reply)
                                } else ToolResult(JSONObject().put("status", "paused"), RunState.PAUSED, reply = reply)
                                "cancel_task" -> ToolResult(JSONObject().put("status", "cancelled"), RunState.CANCELLED, reply = reply)
                                else -> ToolResult(JSONObject().put("status", "completed"), RunState.COMPLETED, reply = reply)
                            }
                        }
                        else -> error("未知工具")
                    }.also { result ->
                        if (call.name in QueryWindow.searchTools || call.name in setOf("read_memory", "read_topic", "read_note")) {
                            if (call.name == "search_notes") {
                                val notes = result.output.optJSONArray("notes")
                                if (notes != null) for (i in 0 until notes.length()) CardQueryMetadata.add(context, db, notes.getJSONObject(i))
                                result.output.optJSONObject("note")?.let { CardQueryMetadata.add(context, db, it) }
                            } else if (call.name == "read_note") CardQueryMetadata.add(context, db, result.output)
                            if (call.name != "search_memory" && !sourceListing) QueryWindow.annotate(result.output, queryWindow)
                            if (call.name in QueryWindow.searchTools && !exactRecall && !sourceListing) currentWindow = queryWindow
                        }
                    }.let { result ->
                        if (result.state == RunState.RUNNING) result else result.copy(reasoningSummary = reasoningSummary)
                    }
                }
            }
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            // The failed transaction has rolled back before the error itself is journaled.
            SessionStore.execute(context, run, call, displayStep = displayStep) { _, _ -> ToolResult(toolFailure(error)) }
        }
        if (call.name == "skill") rememberLoadedSkill(AgentTranscript.toolResult(call.id, call.name, result.output))
        recallPage?.takeIf { result.output.optString("reason") != "duplicate_recall" }?.let { lastRecall = it to call.id }
        if (result.output.optString("status") == "committed" && ChatToolPolicy.isWrite(call.name)) reconcileReminders(result.output)
        publishToolResult(step, result.output)
        return result.state
    }

    private fun publishToolResult(step: ConversationToolStep?, output: JSONObject) {
        if (step != null && toolSteps.none { it.callId == step.callId }) {
            toolSteps += completeToolStep(step, output)
            stream?.publish("", reasoningSummary, toolSteps.toList())
        }
    }

    private fun completeToolStep(step: ConversationToolStep, output: JSONObject): ConversationToolStep {
        val counts = listOf("memories", "topics", "notes", "events", "terms", "changes", "days")
            .mapNotNull { output.optJSONArray(it)?.length() }
        val status = when (output.optString("status")) {
            "awaiting_user" -> "awaiting_user"
            "reused" -> "reused"
            "already_loaded" -> "skipped"
            "denied" -> if (output.optString("reason") in setOf("duplicate_recall", "unverified_write_scope", "dangerous_operations_disabled")) "skipped" else "error"
            "error", "conflict" -> "error"
            "cancelled" -> "cancelled"
            else -> "completed"
        }
        return step.copy(status = status, resultCount = counts.takeIf { it.isNotEmpty() }?.sum())
    }

    private suspend fun orderedNotes(args: JSONObject, range: QueryWindow): JSONObject {
        val query = args.getString("query").trim()
        val cards = CardRepository.list(context).filter { note ->
            note.intakeComplete && !note.archived && note.id != source.id && range.contains(note.createdAt) &&
                (query.isBlank() || com.locusable.admh.ui.cards.cardSearchText(note).any { it.contains(query, ignoreCase = true) })
        }.map { note ->
            JSONObject().put("id", note.id).put("revision", note.revision).put("category", note.category)
                .put("created_at", note.createdAt).put("title", note.title).put("tags", JSONArray(note.tags))
                .put("excerpt", ContentVectors.source(note).take(300))
        }
        return com.locusable.admh.application.memory.OrderedSearch.select(args, range, "note", cards, "created_at")
    }

    private suspend fun search(args: JSONObject, queryWindow: QueryWindow): JSONObject {
        val query = args.getString("query").trim()
        require(query.length <= 300)
        val offsetValue = args.optLong("offset", 0)
        val limit = args.optInt("limit", 10)
        if (offsetValue !in 0..MemoryContextTools.MAX_QUERY_INDEX.toLong() || limit !in 1..100)
            return JSONObject().put("status", "unsupported").put("reason", "unsupported_query_parameters")
        val offset = offsetValue.toInt()
        val cards = CardRepository.list(context).filter { it.intakeComplete && !it.archived && it.id != source.id && queryWindow.contains(it.createdAt) }
        val hybrid = if (query.isBlank()) emptyList() else CardMemoryRepository.search(context, query, source.id, queryWindow.after, queryWindow.before).map { it.id }
        val terms = CardMemoryRepository.terms(query)
        val lexical = cards.filter { record ->
            val text = ContentVectors.source(record)
            query.isBlank() || text.contains(query, ignoreCase = true) || terms.isNotEmpty() && terms.all { text.contains(it, ignoreCase = true) }
        }.map { it.id }
        val byId = cards.associateBy { it.id }
        val ids = (hybrid + lexical).distinct().filter { it in byId }
        val selected = ids.drop(offset).take(minOf(limit, MemoryContextTools.MAX_QUERY_INDEX - offset + 1))
        val next = offset + selected.size
        return JSONObject().put("status", "ok").put("notes", JSONArray(selected.map { id ->
            val note = byId.getValue(id)
            JSONObject().put("id", id).put("revision", note.revision).put("category", note.category).put("archived", note.archived)
                .put("title", note.title).put("tags", JSONArray(note.tags)).put("excerpt", ContentVectors.source(note).take(600))
        })).put("has_more", ids.size > next).put("next_offset", if (next <= MemoryContextTools.MAX_QUERY_INDEX) next else JSONObject.NULL)
            .put("pagination_limited", ids.size > next && next > MemoryContextTools.MAX_QUERY_INDEX)
            .put("retrieval", if (query.isBlank()) "all_notes" else "hybrid_candidates")
    }

    private suspend fun resolveProposal(): RunState {
        val proposal = run.proposal ?: return RunState.RUNNING
        if (run.inputCount <= proposal.getInt("input_count")) {
            return SessionStore.locked(context) { db ->
                db.inTransaction {
                    SessionStore.requireActiveLocked(context, db, run)
                    if (AgentExecutionPreferences.isAutomatic(context)) {
                        SessionStore.stopWaitingForAutomationLocked(context, db, run)
                        RunState.CANCELLED
                    } else {
                        SessionStore.settleLocked(context, db, run, RunState.WAITING_USER)
                        RunState.WAITING_USER
                    }
                }
            }
        }
        val stillValid = proposal.optString("session") == ConfirmationSession.current && proposal.optLong("expires_at") > System.currentTimeMillis()
        val answer = SessionStore.locked(context) { db ->
            SessionStore.requireActiveLocked(context, db, run)
            RecordStorage.metadata(context, run.sourceId)?.optJSONArray("conversationTurns")
                ?.optJSONObject(run.inputCount - 1)?.optJSONObject("clarificationAnswer")
                ?.takeIf { it.optString("questionId") == "${run.sourceId}:${proposal.getString("call_id")}" && it.has("approval") }
                ?.getBoolean("approval")
        }
        val decision = when {
            answer == false -> AuthorizationOutcome.CANCEL
            stillValid && answer == true -> AuthorizationOutcome.APPROVE
            else -> AuthorizationOutcome.REVISE
        }
        checkSettings()
        val proposalCallId = proposal.getString("call_id")
        val id = "authorization:$proposalCallId:${run.inputCount}"
        val pending = pending()?.takeIf { it.name == "authorized_changes" && it.id == id }
        val call = pending ?: ToolCall(id, "authorized_changes", JSONObject().put("outcome", decision.name)).also { call ->
            SessionStore.accept(context, run, JSONObject().put("calls", JSONArray().put(call.toJson())).put("items", JSONArray().put(
                JSONObject().put("type", "function_call").put("call_id", id).put("name", call.name).put("arguments", call.arguments.toString()))))
        }
        val result = try {
            withContext(NonCancellable) {
                SessionStore.execute(context, run, call, resolvesCallId = proposalCallId) { db, active ->
                    val current = checkNotNull(active.proposal)
                    val root = checkNotNull(RecordStorage.metadata(context, active.sourceId))
                    root.remove("operationConfirmation")
                    RecordStorage.persist(context, active.sourceId, root)
                    db.execSQL("UPDATE harness_run SET proposal = NULL WHERE id = ?", arrayOf(active.id))
                    if (decision == AuthorizationOutcome.APPROVE) {
                        require(current.optString("session") == ConfirmationSession.current && current.optLong("expires_at") > System.currentTimeMillis()) { "授权已过期，未执行变更" }
                        require(active.inputCount > current.getInt("input_count")) { "尚无新的用户授权" }
                        val plan = current.getJSONObject("plan")
                        when {
                            plan.has("vocabulary") -> VocabularyTools(context).apply(plan)
                            plan.has("preference_text") -> applyPreference(plan)
                            else -> workspace.apply(db, active, call, plan, approved = true)
                        }
                    } else ToolResult(JSONObject().put("status", "proposal_cancelled")
                        .put("reason", if (decision == AuthorizationOutcome.REVISE && !stillValid) "expired" else decision.name),
                        if (decision == AuthorizationOutcome.CANCEL) RunState.CANCELLED else RunState.RUNNING,
                        statusReason = if (decision == AuthorizationOutcome.CANCEL) "approval_declined" else "")
                }
            }
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            SessionStore.execute(context, run, call, resolvesCallId = proposalCallId) { db, active ->
                db.execSQL("UPDATE harness_run SET proposal = NULL WHERE id = ?", arrayOf(active.id))
                val root = checkNotNull(RecordStorage.metadata(context, active.sourceId))
                root.remove("operationConfirmation")
                RecordStorage.persist(context, active.sourceId, root)
                ToolResult(toolFailure(error))
            }
        }
        reconcileReminders(result.output)
        return result.state
    }

    private fun applyPreference(plan: JSONObject): ToolResult {
        val text = plan.getString("preference_text")
        if (text.isBlank() && !AgentExecutionPreferences.allowsDangerousOperations(context))
            return ChatToolPolicy.dangerousOperationDenied()
        return preferenceResult(ConversationMemory.replace(context, plan.getLong("revision"), text))
    }

    private fun preferenceResult(saved: Boolean): ToolResult = ToolResult(JSONObject()
        .put("status", if (saved) "saved" else "conflict").put("destination", "long_term_memory"))

    private suspend fun reconcileReminders(output: JSONObject) {
        val notes = output.optJSONArray("notes") ?: return
        withContext(NonCancellable) {
            for (index in 0 until notes.length()) {
                val note = notes.getJSONObject(index)
                val id = note.getString("id")
                try {
                    if (note.optBoolean("deleted")) ReminderManager.cancel(context, id)
                    val source = RecordStorage.sourceId(id)
                    CardRepository.list(context).filter { it.sourceId == source }.forEach { ReminderManager.schedule(context, it) }
                } catch (_: Exception) { /* Startup reconciliation retries platform scheduling. */ }
            }
        }
    }
}
