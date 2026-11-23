package com.locusable.admh.application.conversation

import com.locusable.admh.application.agent.SkillTool


import android.content.Context
import com.locusable.admh.agent.AgentLoop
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
import com.locusable.admh.data.settings.ChatReasoningPreferences
import com.locusable.admh.application.authorization.AuthorizationSkill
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
import kotlinx.coroutines.CancellationException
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
    private val requestStreaming: suspend (AiConfig, AiProfile, JSONObject, ((JSONObject) -> Unit)?, (String) -> Unit) -> String =
        ResponsesClient::requestStreaming,
) : SessionJournal<JSONObject, ToolCall> {
    companion object {
        private val sessions = Array(32) { Mutex() }
    }
    private lateinit var run: AgentRun
    private val queryZone = java.time.ZoneId.systemDefault().id
    private var turnAt = source.createdAt
    private var currentWindow: QueryWindow? = null
    private var previousWindow: QueryWindow? = null
    private var stream: ChatPreview.Stream? = null
    private var reasoningSummary = ""
    private val toolSteps = mutableListOf<ConversationToolStep>()
    private var reasoningUnsupported = false
    private val workspace = CardWorkspace(context)
    private val settingsRevision = AiSettings.changes.value
    private val tools = ToolsService<RunState>().apply {
        registerAll(ChatAgentProtocol.tools(), this@ChatAgent::executeRegistered)
    }

    suspend fun run(): RunState = sessions[(context.filesDir.absolutePath + source.agentSessionId).hashCode().ushr(1) % sessions.size].withLock {
        runLocked()
    }

    private suspend fun runLocked(): RunState {
        run = SessionStore.attach(context, source)
        val timing = SessionStore.locked(context) { db -> QueryWindow.history(SessionStore.eventsLocked(db, run.sessionId), source.createdAt) }
        turnAt = timing.first
        currentWindow = timing.second
        previousWindow = timing.third
        return try {

                val authorizationState = resolveProposal()
                if (authorizationState != RunState.RUNNING) return authorizationState
                AgentLoop.create(this@ChatAgent, next = { history ->
                    checkSettings()
                    val task = SessionStore.modelTask(context, run)
                    val memory = com.locusable.admh.data.session.ConversationMemory.read(context)
                    val historyTailIsTool = (history.length() - 1 downTo 0).asSequence().map(history::getJSONObject)
                        .map { it.optString("role") }.firstOrNull { it.isNotBlank() } == "tool"
                    val build = { messages: JSONArray -> ChatAgentProtocol.request(config,
                        JSONArray().put(JSONObject().put("role", "system").put("content",
                            "【任务状态】\n当前任务工作状态（可用 update_task 更新）：$task")).apply {
                            for (index in 0 until messages.length()) put(messages.getJSONObject(index))
                        }, turnAt, queryZone,
                        JSONObject().put("default", QueryWindow.default(turnAt, queryZone).json())
                            .put("current", currentWindow?.json() ?: JSONObject.NULL)
                            .put("previous", previousWindow?.json() ?: JSONObject.NULL),
                        advertisedTools = tools.schemas(),
                        longTermMemory = memory.text).put("_usage_purpose",
                            if (historyTailIsTool) "conversation_tool_step" else "conversation") }
                    val call = request ?: ResponsesClient::request
                    val persist: suspend (JSONArray) -> Unit = { SessionStore.appendCompaction(context, run, history.length(), it) }
                    val summarize: suspend (JSONObject) -> String = { call(config, AiProfile.GENERAL, it) }
                    var requestContext: JSONObject? = null
                    val response = com.locusable.admh.application.agent.SessionCompaction.complete(history, build, persist, summarize, preserveActiveTurn = true) { body ->
                        // Record the changing request-side facts alongside the accepted decision, not just current settings.
                        // The history itself remains in the append-only event/compaction log. Never persist credentials.
                        requestContext = JSONObject().put("version", 1).put("model", config.model.trim())
                            .put("route", ResponsesCompatibility(config).route).put("instructions", body.getString("instructions"))
                            .put("tools", JSONArray(body.getJSONArray("tools").toString()))
                            .put("task", JSONObject(task.toString())).put("longTermMemory", JSONObject()
                                .put("text", memory.text).put("revision", memory.revision).put("through", memory.through).put("offset", memory.offset))
                            .put("max_output_tokens", body.getInt("max_output_tokens"))
                        requestWithOptionalReasoning(body)
                    }
                    ChatAgentProtocol.decode(response, tools::isModelVisible).also { turn ->
                        turn.put("requestContext", checkNotNull(requestContext))
                        if (request != null && ChatReasoningPreferences.enabled(context)) {
                            reasoningSummary = joinReasoning(ResponsesOutput.reasoningSummary(turn.getJSONArray("items")))
                        }
                    }
                }).run()

        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            withContext(NonCancellable) {
                SessionStore.fail(context, run, if (!ready()) com.locusable.admh.appText(com.locusable.admh.R.string.chat_ai_setup_required)
                    else com.locusable.admh.appText(com.locusable.admh.R.string.chat_request_failed, ResponsesClient.userMessage(error)))
            }
            RunState.FAILED
        } finally {
            stream?.close()
            stream = null
        }
    }

    private fun joinReasoning(text: String): String =
        listOf(reasoningSummary, text).filter(String::isNotBlank).joinToString("\n\n").take(12_000)

    private suspend fun requestWithOptionalReasoning(body: JSONObject): String {
        val showReasoning = ChatReasoningPreferences.enabled(context)
        val includeSummary = showReasoning && !reasoningUnsupported
        suspend fun complete(payload: JSONObject, streamReasoning: Boolean) =
            request?.invoke(config, AiProfile.GENERAL, payload) ?: requestWithPreview(payload, streamReasoning)
        if (!includeSummary) return complete(body, showReasoning)
        val withSummary = JSONObject(body.toString()).put("reasoning", JSONObject().put("summary", "auto"))
        return try {
            complete(withSummary, true)
        } catch (error: AiHttpException) {
            if (error.status != 400 || error.code == "context_length_exceeded") throw error
            reasoningUnsupported = true
            complete(body, showReasoning)
        }
    }

    private suspend fun requestWithPreview(body: JSONObject, streamReasoning: Boolean): String {
        val currentStream = previewStream()
        val preview = StringBuilder()
        val summaryParts = linkedMapOf<Pair<Int, Int>, StringBuilder>()
        fun streamedSummary() = summaryParts.values.joinToString("\n\n").trim()
        var lastPreviewAt = -1L
        fun publish() {
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastPreviewAt < 0 || now - lastPreviewAt >= 33) {
                lastPreviewAt = now
                currentStream.publish(preview.toString(), joinReasoning(streamedSummary()), toolSteps.toList())
            }
        }
        val onReasoning: ((JSONObject) -> Unit)? = if (streamReasoning) { event ->
            val key = event.optInt("output_index") to event.optInt("summary_index", event.optInt("content_index"))
            summaryParts.getOrPut(key, ::StringBuilder).append(event.getString("delta"))
            publish()
        } else null
        return requestStreaming(config, AiProfile.GENERAL, body, onReasoning) { delta ->
            preview.append(delta)
            publish()
        }.also { response ->
            if (streamReasoning) {
                val completed = ResponsesOutput.reasoningSummary(JSONObject(response).getJSONArray("output"))
                reasoningSummary = joinReasoning(completed.ifBlank { streamedSummary() })
            }
            currentStream.publish(preview.toString(), reasoningSummary, toolSteps.toList())
        }
    }

    private fun previewStream() =
        stream ?: ChatPreview.start(context, source.id, source.revision, reasoningSummary).also { stream = it }

    private suspend fun checkSettings() {
        currentCoroutineContext().ensureActive()
        check(AiSettings.changes.value == settingsRevision && ready()) { "AI配置已变更，请继续以使用新配置" }
    }

    override suspend fun context(): JSONArray = SessionStore.modelLog(context, run)
    override suspend fun pending(): ToolCall? = SessionStore.pending(context, run)
    override suspend fun accept(turn: JSONObject): ToolCall =
        SessionStore.accept(context, run, turn.put("responseRoute", ResponsesCompatibility(config).route))
    override suspend fun pause(reason: String) = SessionStore.pause(context, run, reason)

    override suspend fun execute(call: ToolCall): RunState {
        return try { tools.execute(call) }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            SessionStore.execute(context, run, call) { _, _ -> ToolResult(toolFailure(error)) }.state
        }
    }

    private suspend fun executeRegistered(call: ToolCall): RunState {
        checkSettings()
        val step = if (call.name in setOf("finish", "cancel_task", "update_task")) null else {
            val detailField = when (call.name) {
                "skill" -> "name"
                "rename_topic" -> "title"
                else -> "query"
            }
            ConversationToolStep(call.name, call.arguments.optString(detailField).trim().take(120),
                reasoningOffset = reasoningSummary.length)
        }
        if (step != null) previewStream().publish("", reasoningSummary, toolSteps + step)
        val result = try {
            val queryWindow = if (call.name in QueryWindow.searchTools && !(call.name == "recall_conversation" && call.arguments.optLong("event_position") > 0))
                QueryWindow.resolve(call.arguments, turnAt, queryZone, currentWindow, previousWindow)
                else currentWindow ?: QueryWindow.default(turnAt, queryZone)
            val prepared = workspace.prepare(call, run)
            val memorySearch = if (call.name == "search_memory") {
                val args = call.arguments
                val limit = args.optInt("limit", 10)
                require(limit in 1..100)
                com.locusable.admh.data.memory.MemoryVectors.search(context, args.getString("query"),
                    queryWindow.after, queryWindow.before, args.optInt("offset", 0), limit + 1, speaker = args.optString("speaker"))
            } else null
            val queryVector = if (call.name == "recall_conversation" || call.name == "search_topics")
                com.locusable.admh.data.session.ConversationVectors.embedQuery(context, call.arguments) else null
            val search = if (call.name == "search_notes") search(call.arguments, queryWindow) else null
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                SessionStore.execute(context, run, call) { db, active ->
                    when (call.name) {
                        "read_long_term_memory" -> {
                            val memory = com.locusable.admh.data.session.ConversationMemory.read(context)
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
                            val events = SessionStore.eventsLocked(db, active.sessionId)
                            require(evidence.isNotBlank() && (0 until events.length()).any {
                                val event = events.getJSONObject(it)
                                event.optString("role") == "user" && event.optString("content").contains(evidence)
                            }) { "evidence 必须逐字匹配当前会话中的一段用户原话；只传原文，去掉前缀、外加引号和上下文解释，不必重读长期记忆。" }
                            val storage = com.locusable.admh.data.session.ConversationMemory
                            require(storage.fits(memory)) { "长期记忆全文不能超过500字，请压缩后重试" }
                            val saved = storage.replace(context, revision, memory)
                            ToolResult(JSONObject().put("status", if (saved) "saved" else "conflict")
                                .put("destination", "long_term_memory"))
                        }
                        "skill" -> ToolResult(SkillTool.load(ChatAgentProtocol.skills(turnAt, queryZone, JSONObject()
                            .put("default", QueryWindow.default(turnAt, queryZone).json())
                            .put("current", currentWindow?.json() ?: JSONObject.NULL)
                            .put("previous", previousWindow?.json() ?: JSONObject.NULL)), call.arguments))
                        "search_topics" -> {
                            val args = call.arguments
                            ToolResult(com.locusable.admh.application.memory.MemoryTopicTools.search(db,
                                args.getString("query"), queryWindow.after, queryWindow.before,
                                args.optInt("offset", 0), args.optInt("limit", 10), queryVector))
                        }
                        "read_topic" -> {
                            val args = call.arguments
                            ToolResult(com.locusable.admh.application.memory.MemoryTopicTools.read(db,
                                args.getString("id"), args.optInt("offset", 0), args.optInt("limit", 10)))
                        }
                        "rename_topic", "update_topic_summary", "dissolve_topic" -> workspace.changeTopic(db, active, call)
                        "memory_overview" -> {
                            val args = call.arguments
                            ToolResult(com.locusable.admh.application.memory.MemoryContextTools.overview(db,
                                queryWindow.after, queryWindow.before,
                                args.optInt("offset", 0), queryZone))
                        }
                        "read_memory_context" -> {
                            val args = call.arguments
                            ToolResult(com.locusable.admh.application.memory.MemoryContextTools.around(db,
                                args.getString("id"), args.optInt("before", 3), args.optInt("after", 3)))
                        }
                        "search_memory" -> {
                            val args = call.arguments
                            val limit = args.optInt("limit", 10)
                            require(limit in 1..100)
                            val offset = args.optInt("offset", 0)
                            val memories = checkNotNull(memorySearch)
                            ToolResult(JSONObject().put("status", "ok").put("memories", JSONArray(memories.take(limit).map { it.json(false) }))
                                .put("has_more", memories.size > limit).put("next_offset", offset + minOf(limit, memories.size)))
                        }
                        "read_memory" -> {
                            val args = call.arguments
                            val memory = checkNotNull(com.locusable.admh.data.memory.MemoryStore.read(db, args.getString("id"))) { "记忆片段不存在" }
                            val offset = args.optInt("offset", 0)
                            val limit = args.optInt("limit", 6000)
                            require(offset in 0..memory.text.length && limit in 1..12_000)
                            val end = minOf(memory.text.length.toLong(), offset.toLong() + limit).toInt()
                            val ranges = db.rawQuery("SELECT ranges FROM harness_read WHERE run_id = ? AND note_id = ? AND revision = 0", arrayOf(active.id, "memory:${memory.id}")).use {
                                if (it.moveToFirst()) JSONArray(it.getString(0)) else JSONArray()
                            }.put(JSONArray(listOf(offset, end)))
                            db.execSQL("INSERT OR REPLACE INTO harness_read(run_id, note_id, revision, ranges) VALUES (?, ?, 0, ?)", arrayOf(active.id, "memory:${memory.id}", ranges.toString()))
                            ToolResult(memory.json().put("status", "ok").put("text", memory.text.substring(offset, end))
                                .put("offset", offset).put("next_offset", end).put("has_more", end < memory.text.length))
                        }
                        "search_notes" -> ToolResult(checkNotNull(search))
                        "read_note" -> workspace.read(db, active, call.arguments)
                        "apply_changes" -> workspace.apply(db, active, call, workspace.plan(db, active, call, prepared))
                        "set_reminder" -> workspace.setReminder(db, active, call)
                        "undo_changes" -> workspace.apply(db, active, call, workspace.undoPlan(db, active, call.arguments.getString("change_id")))
                        "list_changes" -> {
                            val offset = call.arguments.optInt("offset", 0)
                            require(offset in 0..100_000)
                            val changes = JSONArray()
                            db.rawQuery("SELECT id, run_id, snapshots, created_at, undone FROM harness_change WHERE created_at>=? AND created_at<? ORDER BY created_at DESC, rowid DESC LIMIT 101 OFFSET ?", arrayOf(queryWindow.after.toString(), queryWindow.before.toString(), offset.toString())).use { cursor ->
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
                            val more = changes.length() > 100
                            if (more) changes.remove(100)
                            ToolResult(JSONObject().put("status", "ok").put("changes", changes).put("has_more", more).put("next_offset", offset + changes.length()))
                        }
                        "recall_conversation" -> ToolResult(ConversationRecall.query(db, active.sessionId, call.arguments, queryWindow, queryVector))
                        "update_task" -> {
                            require(call.arguments.toString().length <= 8000)
                            db.execSQL("UPDATE harness_run SET task = ?, updated_at = ? WHERE id = ?", arrayOf(call.arguments.toString(), System.currentTimeMillis(), active.id))
                            ToolResult(JSONObject().put("status", "ok").put("task", call.arguments))
                        }
                        "ask_user" -> {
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
                                ToolResult(JSONObject().put("status", "awaiting_user"), RunState.WAITING_USER, question, options)
                            }
                        }
                        "finish", "cancel_task" -> {
                            require(active.proposal == null) { "仍有未解决授权提案，请先等待用户处理" }
                            val message = call.arguments.getString("message").trim()
                            require(message.isNotBlank() && message.length <= 12_000)
                            val outstanding = db.rawQuery("SELECT count(*) FROM harness_call WHERE run_id = ? AND call_id <> ? AND result IS NULL", arrayOf(active.id, call.id)).use { it.moveToFirst(); it.getInt(0) }
                            require(outstanding == 0) { "还有未执行工具，不能提前结束" }
                            val cancelled = call.name == "cancel_task"
                            ToolResult(JSONObject().put("status", if (cancelled) "cancelled" else "completed"),
                                if (cancelled) RunState.CANCELLED else RunState.COMPLETED, message)
                        }
                        else -> error("未知工具")
                    }.also { result ->
                        if (call.name in QueryWindow.searchTools || call.name in setOf("read_memory", "read_memory_context", "read_topic", "read_note")) {
                            if (call.name == "search_notes") {
                                val notes = result.output.getJSONArray("notes")
                                for (i in 0 until notes.length()) CardQueryMetadata.add(context, db, notes.getJSONObject(i))
                            } else if (call.name == "read_note") CardQueryMetadata.add(context, db, result.output)
                            QueryWindow.annotate(result.output, queryWindow)
                            if (call.name in QueryWindow.searchTools && !(call.name == "recall_conversation" && call.arguments.optLong("event_position") > 0)) currentWindow = queryWindow
                        }
                    }.let { result ->
                        if (result.state == RunState.RUNNING) result else result.copy(
                            reasoningSummary = reasoningSummary.takeIf { ChatReasoningPreferences.enabled(context) }.orEmpty(),
                            toolSteps = toolSteps + listOfNotNull(step?.let { completeToolStep(it, result.output) }),
                        )
                    }
                }
            }
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            // The failed transaction has rolled back before the error itself is journaled.
            SessionStore.execute(context, run, call) { _, _ -> ToolResult(toolFailure(error)) }
        }
        reconcileReminders(result.output)
        if (step != null) {
            toolSteps += completeToolStep(step, result.output)
            stream?.publish("", reasoningSummary, toolSteps.toList())
        }
        return result.state
    }

    private fun completeToolStep(step: ConversationToolStep, output: JSONObject): ConversationToolStep {
        val counts = listOf("memories", "topics", "notes", "events", "terms", "changes", "days")
            .mapNotNull { output.optJSONArray(it)?.length() }
        val status = when (output.optString("status")) {
            "awaiting_user" -> "awaiting_user"
            "error", "conflict" -> "error"
            else -> "completed"
        }
        return step.copy(status = status, resultCount = counts.takeIf { it.isNotEmpty() }?.sum())
    }

    private suspend fun search(args: JSONObject, queryWindow: QueryWindow): JSONObject {
        val query = args.getString("query").trim()
        require(query.length <= 300)
        val offset = args.optInt("offset", 0)
        val limit = args.optInt("limit", 10)
        require(offset in 0..100_000 && limit in 1..100)
        val cards = CardRepository.list(context).filter { it.intakeComplete && !it.archived && it.id != source.id && queryWindow.contains(it.createdAt) }
        val hybrid = if (query.isBlank()) emptyList() else CardMemoryRepository.search(context, query, source.id, queryWindow.after, queryWindow.before).map { it.id }
        val terms = CardMemoryRepository.terms(query)
        val lexical = cards.filter { record ->
            val text = ContentVectors.source(record)
            query.isBlank() || text.contains(query, ignoreCase = true) || terms.isNotEmpty() && terms.all { text.contains(it, ignoreCase = true) }
        }.map { it.id }
        val byId = cards.associateBy { it.id }
        val ids = (hybrid + lexical).distinct().filter { it in byId }
        val selected = ids.drop(offset).take(limit)
        return JSONObject().put("status", "ok").put("notes", JSONArray(selected.map { id ->
            val note = byId.getValue(id)
            JSONObject().put("id", id).put("revision", note.revision).put("category", note.category).put("archived", note.archived)
                .put("title", note.title).put("tags", JSONArray(note.tags)).put("excerpt", ContentVectors.source(note).take(600))
        })).put("has_more", ids.size > offset + selected.size).put("next_offset", offset + selected.size)
            .put("retrieval", if (query.isBlank()) "all_notes" else "hybrid_candidates")
    }

    private suspend fun resolveProposal(): RunState {
        val proposal = run.proposal ?: return RunState.RUNNING
        if (run.inputCount <= proposal.getInt("input_count")) {
            SessionStore.locked(context) { db ->
                db.inTransaction {
                    SessionStore.requireActiveLocked(context, db, run)
                    SessionStore.settleLocked(context, db, run, RunState.WAITING_USER, "")
                }
            }
            return RunState.WAITING_USER
        }
        val stillValid = proposal.optString("session") == ConfirmationSession.current && proposal.optLong("expires_at") > System.currentTimeMillis()
        val pending = pending()?.takeIf { it.name == "authorized_changes" }
        val decision = when {
            pending != null && stillValid -> AuthorizationOutcome.valueOf(pending.arguments.getString("outcome"))
            else -> {
                val answer = SessionStore.locked(context) { db ->
                    SessionStore.requireActiveLocked(context, db, run)
                    RecordStorage.metadata(context, run.sourceId)?.optJSONArray("conversationTurns")
                        ?.optJSONObject(run.inputCount - 1)?.optJSONObject("clarificationAnswer")
                        ?.takeIf { it.optString("questionId") == "${run.sourceId}:${proposal.getString("call_id")}" && it.has("approval") }
                        ?.getBoolean("approval")
                }
                when {
                    answer == false -> AuthorizationOutcome.CANCEL
                    !stillValid -> AuthorizationOutcome.REVISE
                    answer == true -> AuthorizationOutcome.APPROVE
                    proposal.optBoolean("explicit_approval") -> AuthorizationOutcome.REVISE
                    else -> {
                        checkSettings()
                        AuthorizationSkill.decide(config, proposal, SessionStore.context(context, run), request ?: ResponsesClient::request)
                    }
                }
            }
        }
        checkSettings()
        val id = "authorization:${proposal.getString("call_id")}:${run.inputCount}"
        val call = pending ?: ToolCall(id, "authorized_changes", JSONObject().put("outcome", decision.name)).also { call ->
            SessionStore.accept(context, run, JSONObject().put("calls", JSONArray().put(call.toJson())).put("items", JSONArray().put(
                JSONObject().put("type", "function_call").put("call_id", id).put("name", call.name).put("arguments", call.arguments.toString()))))
        }
        val result = try {
            withContext(NonCancellable) {
                SessionStore.execute(context, run, call) { db, active ->
                    val current = checkNotNull(active.proposal)
                    val root = checkNotNull(RecordStorage.metadata(context, active.sourceId))
                    root.remove("operationConfirmation")
                    RecordStorage.persist(context, active.sourceId, root)
                    db.execSQL("UPDATE harness_run SET proposal = NULL WHERE id = ?", arrayOf(active.id))
                    if (decision == AuthorizationOutcome.APPROVE) {
                        require(current.optString("session") == ConfirmationSession.current && current.optLong("expires_at") > System.currentTimeMillis()) { "授权已过期，未执行变更" }
                        require(active.inputCount > current.getInt("input_count")) { "尚无新的用户授权" }
                        val plan = current.getJSONObject("plan")
                        if (plan.has("vocabulary")) VocabularyTools(context).deleteApproved(plan)
                        else workspace.apply(db, active, call, plan, approved = true)
                    } else ToolResult(JSONObject().put("status", "proposal_cancelled").put("reason", if (!stillValid) "授权已过期" else decision.name),
                        if (decision == AuthorizationOutcome.CANCEL) RunState.CANCELLED else RunState.RUNNING,
                        if (decision == AuthorizationOutcome.CANCEL) "已取消尚未执行的提案，之前完成的修改保留。" else "")
                }
            }
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            SessionStore.execute(context, run, call) { db, active ->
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
