package com.locusable.admh.application.harness

import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.memory.MemoryVectors

import android.content.Context
import com.locusable.admh.agent.HarnessCall
import com.locusable.admh.agent.HarnessJournal
import com.locusable.admh.agent.NoteHarness
import com.locusable.admh.agent.QueryWindow
import com.locusable.admh.agent.RunState
import com.locusable.admh.agent.skill.SkillSchema
import com.locusable.admh.agent.toolFailure
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.ai.AuthorizationReviewProtocol
import com.locusable.admh.ai.NoteHarnessProtocol
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.harness.HarnessResult
import com.locusable.admh.data.harness.HarnessRun
import com.locusable.admh.data.harness.HarnessStore
import com.locusable.admh.data.index.ContentVectors
import com.locusable.admh.data.memory.CardMemoryRepository
import com.locusable.admh.domain.authorization.AuthorizationOutcome
import com.locusable.admh.domain.authorization.ConfirmationSession
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.reminders.ReminderManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal class NoteHarnessRunner(
    private val context: Context,
    private val source: CardRecord,
    private val config: AiConfig,
    private val request: suspend (AiConfig, AiProfile, JSONObject) -> String = ResponsesClient::request,
    private val ready: suspend () -> Boolean = { AiSettings.ready(context) },
) : HarnessJournal {
    companion object {
        private val sessions = Array(32) { Mutex() }
    }
    private lateinit var run: HarnessRun
    private val queryZone = java.time.ZoneId.systemDefault().id
    private var turnAt = source.createdAt
    private var currentWindow: QueryWindow? = null
    private var previousWindow: QueryWindow? = null
    private val workspace = NoteWorkspace(context)
    private val settingsRevision = AiSettings.changes.value

    suspend fun run(): RunState = sessions[(context.filesDir.absolutePath + source.harnessSessionId).hashCode().ushr(1) % sessions.size].withLock {
        runLocked()
    }

    private suspend fun runLocked(): RunState {
        run = HarnessStore.attach(context, source)
        val timing = HarnessStore.locked(context) { db -> QueryWindow.history(HarnessStore.eventsLocked(db, run.sessionId), source.createdAt) }
        turnAt = timing.first
        currentWindow = timing.second
        previousWindow = timing.third
        return try {
            withTimeoutOrNull(if (config.supportsThinking && config.thinkingEnabled) 180_000L else 120_000L) {
                val authorizationState = resolveProposal()
                if (authorizationState != RunState.RUNNING) return@withTimeoutOrNull authorizationState
                NoteHarness(this@NoteHarnessRunner, next = { history ->
                    checkSettings()
                    val body = NoteHarnessProtocol.request(config, history, turnAt, queryZone,
                        JSONObject().put("default", QueryWindow.default(turnAt, queryZone).json())
                            .put("current", currentWindow?.json() ?: JSONObject.NULL)
                            .put("previous", previousWindow?.json() ?: JSONObject.NULL))
                    NoteHarnessProtocol.decode(request(config, AiProfile.GENERAL, body))
                }).run()
            } ?: withContext(NonCancellable) {
                HarnessStore.finish(context, run, com.locusable.admh.appText(com.locusable.admh.R.string.chat_request_timeout))
                RunState.COMPLETED
            }
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            withContext(NonCancellable) {
                HarnessStore.finish(context, run, if (!ready()) com.locusable.admh.appText(com.locusable.admh.R.string.chat_ai_setup_required)
                    else com.locusable.admh.appText(com.locusable.admh.R.string.chat_request_failed, ResponsesClient.userMessage(error)))
            }
            RunState.COMPLETED
        }
    }

    private suspend fun checkSettings() {
        currentCoroutineContext().ensureActive()
        check(AiSettings.changes.value == settingsRevision && ready()) { "AI配置已变更，请继续以使用新配置" }
    }

    override suspend fun context(): JSONArray = HarnessStore.context(context, run)
    override suspend fun pending(): HarnessCall? = HarnessStore.pending(context, run)
    override suspend fun accept(command: JSONObject): HarnessCall = HarnessStore.accept(context, run, command)
    override suspend fun pause(reason: String) = HarnessStore.pause(context, run, reason)

    override suspend fun execute(call: HarnessCall): RunState {
        checkSettings()
        val result = try {
            require(!call.arguments.has("_argumentError")) { call.arguments.optString("_argumentError") }
            val schema = NoteHarnessProtocol.schemas(includeInternal = true)[call.name] ?: error("未知工具：${call.name}")
            SkillSchema.validate("note_harness", schema, call.arguments, "arguments")
            val queryWindow = if (call.name in QueryWindow.searchTools && !(call.name == "recall_conversation" && call.arguments.optLong("event_position") > 0))
                QueryWindow.resolve(call.arguments, turnAt, queryZone, currentWindow, previousWindow)
                else currentWindow ?: QueryWindow.default(turnAt, queryZone)
            val prepared = workspace.prepare(call, run)
            val memorySearch = if (call.name == "search_memory") {
                val args = call.arguments
                val limit = args.optInt("limit", 10)
                require(limit in 1..20)
                com.locusable.admh.data.memory.MemoryVectors.search(context, args.getString("query"),
                    queryWindow.after, queryWindow.before, args.optInt("offset", 0), limit + 1, speaker = args.optString("speaker"))
            } else null
            val conversationVector = if (call.name == "recall_conversation")
                com.locusable.admh.data.harness.ConversationVectors.embedQuery(context, call.arguments) else null
            val search = if (call.name == "search_notes") search(call.arguments, queryWindow) else null
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                HarnessStore.execute(context, run, call) { db, active ->
                    when (call.name) {
                        "search_topics" -> {
                            val args = call.arguments
                            HarnessResult(com.locusable.admh.capture.MemoryTopicTools.search(db,
                                args.getString("query"), queryWindow.after, queryWindow.before,
                                args.optInt("offset", 0), args.optInt("limit", 10)))
                        }
                        "read_topic" -> {
                            val args = call.arguments
                            HarnessResult(com.locusable.admh.capture.MemoryTopicTools.read(db,
                                args.getString("id"), args.optInt("offset", 0), args.optInt("limit", 10)))
                        }
                        "memory_overview" -> {
                            val args = call.arguments
                            HarnessResult(com.locusable.admh.capture.MemoryContextTools.overview(db,
                                queryWindow.after, queryWindow.before,
                                args.optInt("offset", 0), queryZone))
                        }
                        "read_memory_context" -> {
                            val args = call.arguments
                            HarnessResult(com.locusable.admh.capture.MemoryContextTools.around(db,
                                args.getString("id"), args.optInt("before", 3), args.optInt("after", 3)))
                        }
                        "search_memory" -> {
                            val args = call.arguments
                            val limit = args.optInt("limit", 10)
                            require(limit in 1..20)
                            val offset = args.optInt("offset", 0)
                            val memories = checkNotNull(memorySearch)
                            HarnessResult(JSONObject().put("status", "ok").put("memories", JSONArray(memories.take(limit).map { it.json(false) }))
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
                            HarnessResult(memory.json().put("status", "ok").put("text", memory.text.substring(offset, end))
                                .put("offset", offset).put("next_offset", end).put("has_more", end < memory.text.length))
                        }
                        "search_notes" -> HarnessResult(checkNotNull(search))
                        "read_note" -> workspace.read(db, active, call.arguments)
                        "apply_changes" -> workspace.apply(db, active, call, workspace.plan(db, active, call, prepared))
                        "undo_changes" -> workspace.apply(db, active, call, workspace.undoPlan(db, active, call.arguments.getString("change_id")))
                        "list_changes" -> {
                            val offset = call.arguments.optInt("offset", 0)
                            require(offset in 0..100_000)
                            val changes = JSONArray()
                            db.rawQuery("SELECT id, run_id, snapshots, created_at, undone FROM harness_change WHERE created_at>=? AND created_at<? ORDER BY created_at DESC, rowid DESC LIMIT 21 OFFSET ?", arrayOf(queryWindow.after.toString(), queryWindow.before.toString(), offset.toString())).use { cursor ->
                                while (cursor.moveToNext()) changes.put(JSONObject().put("change_id", cursor.getString(0)).put("run_id", cursor.getString(1))
                                    .put("notes", JSONArray().apply {
                                        val snapshots = JSONArray(cursor.getString(2))
                                        for (index in 0 until snapshots.length()) {
                                            val snapshot = snapshots.getJSONObject(index)
                                            put(JSONObject().put("source_id", snapshot.getString("id")).put("content", snapshot.getJSONObject("after").optString("text").take(200)))
                                        }
                                    }).put("at", cursor.getLong(3)).put("undone", cursor.getInt(4) != 0))
                            }
                            val more = changes.length() > 20
                            if (more) changes.remove(20)
                            HarnessResult(JSONObject().put("status", "ok").put("changes", changes).put("has_more", more).put("next_offset", offset + changes.length()))
                        }
                        "recall_conversation" -> HarnessResult(ConversationRecall.query(db, active.sessionId, call.arguments, queryWindow, conversationVector))
                        "update_task" -> {
                            require(call.arguments.toString().length <= 8000)
                            db.execSQL("UPDATE harness_run SET task = ?, updated_at = ? WHERE id = ?", arrayOf(call.arguments.toString(), System.currentTimeMillis(), active.id))
                            HarnessResult(JSONObject().put("status", "ok").put("task", call.arguments))
                        }
                        "ask_user" -> {
                            val question = call.arguments.getString("question").trim()
                            require(question.isNotBlank() && question.length <= 4000)
                            HarnessResult(JSONObject().put("status", "awaiting_user"), RunState.WAITING_USER, question)
                        }
                        "finish", "cancel_task" -> {
                            require(active.proposal == null) { "仍有未解决授权提案，请先等待用户处理" }
                            val message = call.arguments.getString("message").trim()
                            require(message.isNotBlank() && message.length <= 12_000)
                            val outstanding = db.rawQuery("SELECT count(*) FROM harness_call WHERE run_id = ? AND call_id <> ? AND result IS NULL", arrayOf(active.id, call.id)).use { it.moveToFirst(); it.getInt(0) }
                            require(outstanding == 0) { "还有未执行工具，不能提前结束" }
                            val cancelled = call.name == "cancel_task"
                            HarnessResult(JSONObject().put("status", if (cancelled) "cancelled" else "completed"),
                                if (cancelled) RunState.CANCELLED else RunState.COMPLETED, message)
                        }
                        else -> error("未知工具")
                    }.also { result ->
                        if (call.name in QueryWindow.searchTools || call.name in setOf("read_memory", "read_memory_context", "read_topic", "read_note")) {
                            if (call.name == "search_notes") {
                                val notes = result.output.getJSONArray("notes")
                                for (i in 0 until notes.length()) NoteQueryMetadata.add(context, db, notes.getJSONObject(i))
                            } else if (call.name == "read_note") NoteQueryMetadata.add(context, db, result.output)
                            QueryWindow.annotate(result.output, queryWindow)
                            if (call.name in QueryWindow.searchTools && !(call.name == "recall_conversation" && call.arguments.optLong("event_position") > 0)) currentWindow = queryWindow
                        }
                    }
                }
            }
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            // The failed transaction has rolled back before the error itself is journaled.
            HarnessStore.execute(context, run, call) { _, _ -> HarnessResult(toolFailure(error)) }
        }
        reconcileReminders(result.output)
        return result.state
    }

    private suspend fun search(args: JSONObject, queryWindow: QueryWindow): JSONObject {
        val query = args.getString("query").trim()
        require(query.length <= 300)
        val offset = args.optInt("offset", 0)
        val limit = args.optInt("limit", 10)
        require(offset in 0..100_000 && limit in 1..20)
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
            HarnessStore.locked(context) { db ->
                db.inTransaction {
                    HarnessStore.requireActiveLocked(context, db, run)
                    HarnessStore.settleLocked(context, db, run, RunState.WAITING_USER, "提案尚未执行，请确认执行、修改要求或取消。")
                }
            }
            return RunState.WAITING_USER
        }
        val stillValid = proposal.optString("session") == ConfirmationSession.current && proposal.optLong("expires_at") > System.currentTimeMillis()
        val pending = pending()?.takeIf { it.name == "authorized_changes" }
        val decision = if (pending != null && stillValid) AuthorizationOutcome.valueOf(pending.arguments.getString("outcome")) else if (stillValid) {
            checkSettings()
            AuthorizationReviewProtocol.decide(config, proposal, context(), request)
        } else AuthorizationOutcome.REVISE
        checkSettings()
        val id = "authorization:${proposal.getString("call_id")}:${run.inputCount}"
        val call = pending ?: HarnessCall(id, "authorized_changes", JSONObject().put("outcome", decision.name)).also { call ->
            HarnessStore.accept(context, run, JSONObject().put("calls", JSONArray().put(call.toJson())).put("items", JSONArray().put(
                JSONObject().put("type", "function_call").put("call_id", id).put("name", call.name).put("arguments", call.arguments.toString()))))
        }
        val result = try {
            withContext(NonCancellable) {
                HarnessStore.execute(context, run, call) { db, active ->
                    val current = checkNotNull(active.proposal)
                    val root = checkNotNull(RecordStorage.metadata(context, active.sourceId))
                    root.remove("operationConfirmation")
                    RecordStorage.persist(context, active.sourceId, root)
                    db.execSQL("UPDATE harness_run SET proposal = NULL WHERE id = ?", arrayOf(active.id))
                    if (decision == AuthorizationOutcome.APPROVE) {
                        require(current.optString("session") == ConfirmationSession.current && current.optLong("expires_at") > System.currentTimeMillis()) { "授权已过期，未执行变更" }
                        require(active.inputCount > current.getInt("input_count")) { "尚无新的用户授权" }
                        workspace.apply(db, active, call, current.getJSONObject("plan"), approved = true)
                    } else HarnessResult(JSONObject().put("status", "proposal_cancelled").put("reason", if (!stillValid) "授权已过期" else decision.name),
                        if (decision == AuthorizationOutcome.CANCEL) RunState.CANCELLED else RunState.RUNNING,
                        if (decision == AuthorizationOutcome.CANCEL) "已取消尚未执行的提案，之前完成的修改保留。" else "")
                }
            }
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            HarnessStore.execute(context, run, call) { db, active ->
                db.execSQL("UPDATE harness_run SET proposal = NULL WHERE id = ?", arrayOf(active.id))
                val root = checkNotNull(RecordStorage.metadata(context, active.sourceId))
                root.remove("operationConfirmation")
                RecordStorage.persist(context, active.sourceId, root)
                HarnessResult(toolFailure(error))
            }
        }
        reconcileReminders(result.output)
        return result.state
    }

    private suspend fun reconcileReminders(output: JSONObject) {
        val notes = output.optJSONArray("notes") ?: return
        withContext(NonCancellable) {
            for (index in 0 until notes.length()) {
                val id = notes.getJSONObject(index).getString("id")
                try {
                    val source = RecordStorage.sourceId(id)
                    CardRepository.list(context).filter { it.sourceId == source }.forEach { ReminderManager.schedule(context, it) }
                } catch (_: Exception) { /* Startup reconciliation retries platform scheduling. */ }
            }
        }
    }
}
