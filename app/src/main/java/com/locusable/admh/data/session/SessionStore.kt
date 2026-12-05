package com.locusable.admh.data.session

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.settings.AgentExecutionPreferences
import com.locusable.admh.agent.AgentTranscript
import com.locusable.admh.agent.RunState
import com.locusable.admh.agent.SessionContext
import com.locusable.admh.tools.ToolBatch
import com.locusable.admh.tools.ToolCall
import com.locusable.admh.tools.canonicalJson
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.conversation.NoteReference
import com.locusable.admh.domain.conversation.ConversationToolStep
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class AgentRun(
    val id: String, val sessionId: String, val sourceId: String, val sourceRevision: Int,
    val inputCount: Int, val state: RunState, val task: JSONObject, val proposal: JSONObject?,
)

internal data class ToolResult(val output: JSONObject, val state: RunState = RunState.RUNNING, val message: String = "",
    val clarificationOptions: List<String> = emptyList(), val questions: JSONArray? = null, val reasoningSummary: String = "",
    val reuseKey: String? = null)
internal data class SessionMessage(val text: String, val fromUser: Boolean, val references: List<NoteReference> = emptyList())

/** All methods ending in Locked run under RecordStorage.mutex. */
internal object SessionStore {
    // Also stays set while a budget continuation is running, so a failed/offline request can pause again.
    private const val CONTINUATION = "chatBudgetContinuation"
    const val MAX_CALLS_PER_DECISION = 16
    const val CHAT_BUDGET_RESUMED = "chat_budget_resumed"
    const val REPEATED_MODEL_ROUND = "repeated_model_round"

    fun clearChatContinuation(input: JSONObject) {
        input.remove(CONTINUATION)
    }

    private fun resumableLocked(context: Context, db: SQLiteDatabase, source: CardRecord): Pair<JSONObject, AgentRun>? {
        if (AgentExecutionPreferences.isAutomatic(context)) return null
        val root = RecordStorage.metadata(context, source.id) ?: return null
        if (root.optInt("revision") != source.revision || root.optString("aiState") != "needs_confirmation" ||
            root.optBoolean("archived") || root.optBoolean("harnessListening")) return null
        val run = findLocked(db, source.id) ?: return null
        if (run.state != RunState.PAUSED || run.sourceRevision != source.revision ||
            !sessionOpenLocked(context, db, run.sessionId)) return null
        return root to run
    }

    suspend fun canResumeChat(context: Context, source: CardRecord): Boolean = locked(context) { db ->
        resumableLocked(context, db, source) != null
    }

    suspend fun resumeChat(context: Context, source: CardRecord): Boolean = locked(context) { db ->
        db.inTransaction {
            val (root, run) = resumableLocked(context, db, source) ?: return@inTransaction false
            root.remove("intakeReview")
            root.put("aiState", "pending").put("revision", source.revision + 1).put(CONTINUATION, true)
            RecordStorage.persist(context, source.id, root)
            appendLocked(db, run.sessionId, run.id, JSONObject().put("role", "system")
                .put(CHAT_BUDGET_RESUMED, true)
                .put("content", "用户已选择继续同一任务。沿用原始请求及其时间范围，从已保存的工具结果继续；不要重复已完成的操作。"))
            RecordStorage.markChanged(context, source.id)
            true
        }
    }

    suspend fun setAutomaticChatExecution(context: Context, enabled: Boolean) = locked(context) { db ->
        if (enabled) db.inTransaction {
            val session = currentSessionLocked(context) ?: return@inTransaction
            val ids = db.rawQuery("SELECT source_id FROM harness_run WHERE session_id=? AND state IN ('WAITING_USER','PAUSED')",
                arrayOf(session)).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
            for (id in ids) {
                val root = RecordStorage.metadata(context, id) ?: continue
                val run = findLocked(db, id) ?: continue
                if (root.optString("aiState") == "needs_confirmation" && root.optInt("revision") == run.sourceRevision &&
                    !root.optBoolean("archived") && !root.optBoolean("harnessListening")) stopWaitingForAutomationLocked(context, db, run)
            }
        }
        AgentExecutionPreferences.setAutomatic(context, enabled)
    }

    fun stopWaitingForAutomationLocked(context: Context, db: SQLiteDatabase, run: AgentRun) {
        val message = appText(R.string.chat_automatic_cleared_checkpoint)
        resolvePendingLocked(db, run, "cancelled", message)
        settleLocked(context, db, run, RunState.CANCELLED, message)
    }

    private fun closedAt(context: Context): Long = com.locusable.admh.data.settings.StoragePreferences.get(context, "harness_sessions")
        .getLong(context.filesDir.absolutePath, 0)

    fun sessionLocked(context: Context): String {
        val db = RecordStorage.database(context).writableDatabase
        val cutoff = closedAt(context)
        return db.rawQuery("SELECT id FROM harness_session WHERE closed_at IS NULL AND created_at > ? ORDER BY created_at DESC LIMIT 1", arrayOf(cutoff.toString())).use {
            if (it.moveToFirst()) it.getString(0) else UUID.randomUUID().toString().also { id ->
                db.execSQL("INSERT INTO harness_session(id, created_at) VALUES (?, ?)", arrayOf(id, maxOf(System.currentTimeMillis(), cutoff + 1)))
            }
        }
    }

    suspend fun interruptForInput(context: Context, expected: CardRecord): CardRecord? = locked(context) { db ->
        db.inTransaction {
            val root = RecordStorage.metadata(context, expected.id) ?: return@inTransaction null
            if (root.optInt("revision") != expected.revision || root.optString("aiState") != "pending" || root.optBoolean("archived")) return@inTransaction null
            val session = root.optString("harnessSessionId")
            if (session.isBlank() || !sessionOpenLocked(context, db, session)) return@inTransaction null
            root.put("harnessListening", true).put("aiState", "needs_confirmation").put("revision", expected.revision + 1)
                .put("intakeReview", JSONObject().put("question", "正在听取补充，原任务已暂停。"))
            RecordStorage.persist(context, expected.id, root)
            db.execSQL("UPDATE harness_run SET state = 'PAUSED', source_revision = ?, updated_at = ? WHERE source_id = ?",
                arrayOf(expected.revision + 1, System.currentTimeMillis(), expected.id))
            RecordStorage.markChanged(context, expected.id)
            RecordStorage.read(context, expected.id)
        }
    }

    suspend fun resumeInterruptedInput(context: Context, sourceId: String, revision: Int): Boolean = locked(context) { db ->
        db.inTransaction {
            val root = RecordStorage.metadata(context, sourceId) ?: return@inTransaction false
            if (!root.optBoolean("harnessListening") || root.optInt("revision") != revision || root.optBoolean("archived") ||
                !sessionOpenLocked(context, db, root.optString("harnessSessionId"))) return@inTransaction false
            root.remove("harnessListening")
            root.remove("intakeReview")
            root.put("aiState", "pending").put("revision", revision + 1).put("aiError", "")
            RecordStorage.persist(context, sourceId, root)
            RecordStorage.markChanged(context, sourceId)
            true
        }
    }

    suspend fun attach(context: Context, source: CardRecord): AgentRun = locked(context) { db ->
        db.inTransaction { attachLocked(context, db, source) }
    }

    private fun attachLocked(context: Context, db: SQLiteDatabase, source: CardRecord): AgentRun {
            val root = checkNotNull(RecordStorage.metadata(context, source.id))
            if (root.optInt("revision") != source.revision || root.optString("aiState") != "pending" || root.optBoolean("archived"))
                throw CancellationException("输入已更新或任务已结束")
            val session = root.getString("harnessSessionId")
            if (!sessionOpenLocked(context, db, session)) throw CancellationException("会话已关闭")
            val previous = findLocked(db, source.id)
            val turns = root.optJSONArray("conversationTurns") ?: JSONArray().put(JSONObject().put("text", root.getString("text")).put("at", root.getLong("createdAt")))
            val now = System.currentTimeMillis()
            val id = previous?.id ?: UUID.randomUUID().toString()
            if (previous == null) db.execSQL("""INSERT INTO harness_run
                (id, session_id, source_id, source_revision, input_count, state, created_at, updated_at)
                VALUES (?, ?, ?, ?, 0, 'RUNNING', ?, ?)""", arrayOf(id, session, source.id, source.revision, now, now))
            else if (previous.inputCount < turns.length()) {
                // A finalized correction supersedes outstanding calls, not already committed changes.
                resolvePendingLocked(db, previous, "superseded", "用户已补充或纠正，旧调用未执行。")
            }
            for (index in (previous?.inputCount ?: 0) until turns.length()) {
                val turn = turns.getJSONObject(index)
                appendLocked(db, session, id, JSONObject().put("role", "user").put("content", turn.getString("text"))
                    .put("at", turn.getLong("at")).apply {
                        turn.optJSONObject("clarificationAnswer")?.let { put("clarificationAnswer", it) }
                    })
            }
            db.execSQL("UPDATE harness_run SET source_revision = ?, input_count = ?, state = 'RUNNING', updated_at = ? WHERE id = ?",
                arrayOf(source.revision, turns.length(), now, id))
            return checkNotNull(findLocked(db, source.id))
    }

    fun findLocked(db: SQLiteDatabase, sourceId: String): AgentRun? = db.rawQuery(
        "SELECT id, session_id, source_id, source_revision, input_count, state, task, proposal FROM harness_run WHERE source_id = ?", arrayOf(sourceId)
    ).use { cursor ->
        if (!cursor.moveToFirst()) null else AgentRun(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getInt(3),
            cursor.getInt(4), RunState.valueOf(cursor.getString(5)), JSONObject(cursor.getString(6)),
            cursor.getString(7)?.let(::JSONObject))
    }

    fun requireActiveLocked(context: Context, db: SQLiteDatabase, expected: AgentRun): AgentRun {
        val run = checkNotNull(findLocked(db, expected.sourceId))
        val source = RecordStorage.metadata(context, expected.sourceId)
        if (run.sourceRevision != expected.sourceRevision || run.state != RunState.RUNNING || source == null ||
            source.optInt("revision") != run.sourceRevision || source.optBoolean("archived") ||
            source.optString("aiState") != "pending" || !sessionOpenLocked(context, db, run.sessionId))
            throw CancellationException("任务已暂停、关闭或被新输入替代")
        return run
    }

    suspend fun context(context: Context, run: AgentRun): JSONArray = locked(context) { db ->
        requireActiveLocked(context, db, run)
        val events = eventsLocked(db, run.sessionId)
        val original = JSONArray()
        for (index in 0 until events.length()) {
            val event = events.getJSONObject(index)
            if (!event.has("compaction") && !event.has("surface_replace") && !event.has("turn_end")) original.put(event)
        }
        SessionContext.build(original, checkNotNull(findLocked(db, run.sourceId)).task)
    }

    suspend fun modelLog(context: Context, run: AgentRun): JSONArray = locked(context) { db ->
        requireActiveLocked(context, db, run)
        eventsLocked(db, run.sessionId)
    }

    suspend fun modelTask(context: Context, run: AgentRun): JSONObject = locked(context) { db ->
        requireActiveLocked(context, db, run).task
    }

    suspend fun appendCompaction(context: Context, run: AgentRun, expectedSize: Int, events: JSONArray) = locked(context) { db ->
        db.inTransaction {
            requireActiveLocked(context, db, run)
            val size = db.rawQuery("SELECT COUNT(*) FROM harness_event WHERE session_id = ?", arrayOf(run.sessionId))
                .use { cursor -> check(cursor.moveToFirst()); cursor.getInt(0) }
            if (size != expectedSize) throw CancellationException("会话历史已变化")
            for (index in 0 until events.length()) appendLocked(db, run.sessionId, run.id, events.getJSONObject(index))
        }
    }

    enum class CompactionResult { COMPACTED, NO_CHANGE, BUSY, STALE }

    suspend fun compactIdle(context: Context, project: suspend (JSONArray) -> JSONArray?): CompactionResult {
        val (session, history) = locked(context) { db ->
            val session = currentSessionLocked(context) ?: return@locked null
            session to if (hasUnsettledInput(db, session)) null else eventsLocked(db, session)
        } ?: return CompactionResult.NO_CHANGE
        if (history == null) return CompactionResult.BUSY
        val last = history.optJSONObject(history.length() - 1) ?: return CompactionResult.NO_CHANGE
        val projected = project(history) ?: return CompactionResult.NO_CHANGE
        return locked(context) { db ->
            db.inTransaction {
                val lastPosition = db.rawQuery("SELECT MAX(position) FROM harness_event WHERE session_id=?", arrayOf(session))
                    .use { check(it.moveToFirst()); it.getLong(0) }
                if (currentSessionLocked(context) != session || hasUnsettledInput(db, session) || lastPosition != last.getLong("journal_position"))
                    return@inTransaction CompactionResult.STALE
                val runId = last.getString("journal_run_id")
                for (index in 0 until projected.length()) appendLocked(db, session, runId, projected.getJSONObject(index))
                CompactionResult.COMPACTED
            }
        }
    }

    private fun hasUnsettledInput(db: SQLiteDatabase, session: String): Boolean = db.rawQuery("""
        SELECT 1 FROM recording WHERE COALESCE(archived, 0)=0
        AND aiState IN ('pending', 'awaiting_model', 'needs_confirmation')
        AND json_extract(details, '$.harnessSessionId')=? LIMIT 1
    """.trimIndent(), arrayOf(session)).use { it.moveToFirst() }

    suspend fun pending(context: Context, run: AgentRun): ToolCall? = locked(context) { db ->
        requireActiveLocked(context, db, run)
        db.rawQuery("SELECT call_id, name, arguments FROM harness_call WHERE run_id = ? AND result IS NULL ORDER BY sequence LIMIT 1", arrayOf(run.id)).use {
            if (it.moveToFirst()) ToolCall(it.getString(0), it.getString(1), JSONObject(it.getString(2))) else null
        }
    }

    suspend fun accept(context: Context, run: AgentRun, response: JSONObject): ToolCall = locked(context) { db ->
        db.inTransaction {
            requireActiveLocked(context, db, run)
            val items = response.getJSONArray("calls")
            require(items.length() in 1..MAX_CALLS_PER_DECISION)
            val calls = List(items.length()) { ToolCall.fromJson(items.getJSONObject(it)) }
            val fresh = ToolBatch.newCalls(calls) { id ->
                db.rawQuery("SELECT name, arguments FROM harness_call WHERE run_id=? AND call_id=?", arrayOf(run.id, id)).use {
                    if (it.moveToFirst()) ToolCall(id, it.getString(0), JSONObject(it.getString(1))) else null
                }
            }
            for (call in fresh) db.execSQL("INSERT INTO harness_call(run_id, call_id, name, arguments) VALUES (?, ?, ?, ?)",
                arrayOf(run.id, call.id, call.name, call.arguments.toString()))
            if (fresh.isNotEmpty()) {
                val event = JSONObject().put("role", "assistant").put("content", "")
                    .put("responseItems", ToolBatch.retainCalls(response.getJSONArray("items"), fresh))
                    .put("responseRoute", response.optString("responseRoute").takeIf(String::isNotBlank))
                attachRequestContext(db, run, response, event)
                appendLocked(db, run.sessionId, run.id, event)
                for (call in fresh) db.execSQL(
                    "UPDATE harness_call SET decision_position=last_insert_rowid() WHERE run_id=? AND call_id=?",
                    arrayOf(run.id, call.id))
            } else if (response.has("requestContext")) {
                val replayedTopics = calls.all { it.name == "search_topics" }
                appendLocked(db, run.sessionId, run.id, JSONObject().put("role", "system")
                    .put(REPEATED_MODEL_ROUND, true).put("replayed_topic_read", replayedTopics)
                    .put("replayed_call_ids", JSONArray(calls.map(ToolCall::id)))
                    .put("content", "本轮只重复了已有工具调用，未重复执行。请使用已有回执继续。"))
            }
            fresh.firstOrNull() ?: calls.first()
        }
    }

    private fun attachRequestContext(db: SQLiteDatabase, run: AgentRun, response: JSONObject, event: JSONObject) {
        val snapshot = response.optJSONObject("requestContext") ?: return
        val previous = db.rawQuery("SELECT position, payload FROM harness_event WHERE session_id = ? AND json_type(payload, '$.requestContext') = 'object' ORDER BY position DESC LIMIT 1",
            arrayOf(run.sessionId)).use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) to JSONObject(cursor.getString(1)).getJSONObject("requestContext") else null
        }
        if (previous != null && canonicalJson(previous.second) == canonicalJson(snapshot)) event.put("requestContextPosition", previous.first)
        else event.put("requestContext", snapshot)
    }

    suspend fun toolStep(context: Context, run: AgentRun, call: ToolCall): JSONArray? = locked(context) { db ->
        requireActiveLocked(context, db, run)
        val (position, result) = db.rawQuery("""
            SELECT decision_position, result FROM harness_call WHERE run_id=? AND call_id=?
        """.trimIndent(), arrayOf(run.id, call.id)).use {
            check(it.moveToFirst()) { "工具调用尚未写入日志" }
            (if (it.isNull(0)) null else it.getLong(0)) to it.getString(1)
        }
        if (result != null) return@locked null
        val decision = position ?: db.rawQuery("""
            SELECT e.position FROM harness_event e, json_each(e.payload, '$.responseItems') item
            WHERE e.session_id=? AND e.run_id=? AND json_extract(item.value, '$.call_id')=?
            ORDER BY e.position LIMIT 1
        """.trimIndent(), arrayOf(run.sessionId, run.id, call.id)).use { if (it.moveToFirst()) it.getLong(0) else null }
        if (decision == null) return@locked JSONArray()
        db.rawQuery("""
            SELECT COALESCE(json_extract(e.payload, '$.requestContext.tools'), json_extract(s.payload, '$.requestContext.tools'))
            FROM harness_event e LEFT JOIN harness_event s
                ON s.position=json_extract(e.payload, '$.requestContextPosition') AND s.session_id=e.session_id
            WHERE e.position=?
        """.trimIndent(), arrayOf(decision.toString())).use {
            if (it.moveToFirst() && !it.isNull(0)) JSONArray(it.getString(0)) else JSONArray()
        }
    }

    suspend fun execute(context: Context, run: AgentRun, call: ToolCall,
        displayStep: ((JSONObject) -> ConversationToolStep?)? = null,
        resolvesCallId: String? = null,
        action: (SQLiteDatabase, AgentRun) -> ToolResult): ToolResult =
        checkNotNull(executeIf(context, run, call, displayStep, resolvesCallId, action))

    suspend fun executeIf(context: Context, run: AgentRun, call: ToolCall,
        displayStep: ((JSONObject) -> ConversationToolStep?)? = null,
        resolvesCallId: String? = null,
        action: (SQLiteDatabase, AgentRun) -> ToolResult?): ToolResult? = locked(context) { db ->
        db.inTransaction {
            val active = requireActiveLocked(context, db, run)
            val saved = db.rawQuery("SELECT name, arguments, result FROM harness_call WHERE run_id = ? AND call_id = ?", arrayOf(run.id, call.id)).use {
                check(it.moveToFirst()) { "工具调用尚未写入日志" }
                ToolCall.requireSame(ToolCall(call.id, it.getString(0), JSONObject(it.getString(1))), call)
                it.getString(2)
            }
            if (saved != null) return@inTransaction ToolResult(JSONObject(saved))
            val result = action(db, active) ?: return@inTransaction null
            db.execSQL("UPDATE harness_call SET result=?, reuse_key=? WHERE run_id=? AND call_id=?",
                arrayOf(result.output.toString(), result.reuseKey, run.id, call.id))
            val receipt = AgentTranscript.toolResult(call.id, call.name, result.output)
            displayStep?.invoke(result.output)?.let {
                receipt.put("toolStep", it.copy(callId = call.id).json()).put("toolStepRevision", active.sourceRevision)
            }
            if (resolvesCallId != null) {
                val status = when (result.output.optString("status")) {
                    "proposal_cancelled" -> if (result.output.optString("reason") == "expired") "expired" else "cancelled"
                    "expired" -> "expired"
                    "error", "conflict", "denied" -> "error"
                    else -> "completed"
                }
                receipt.put("toolResolution", JSONObject().put("callId", resolvesCallId).put("status", status))
            }
            appendLocked(db, run.sessionId, run.id, receipt)
            if (result.state == RunState.WAITING_USER) resolvePendingLocked(db, active, "cancelled", "等待用户输入，未执行批次中其余工具。")
            if (result.state != RunState.RUNNING)
                settleLocked(context, db, active, result.state, result.message, result.clarificationOptions,
                    questionId = if (call.name == "ask_user") "${run.id}:${call.id}" else null, questions = result.questions,
                    reasoningSummary = result.reasoningSummary)
            else if (resolvesCallId != null) RecordStorage.markChanged(context, run.sourceId)
            result
        }
    }

    fun reusableReadLocked(db: SQLiteDatabase, run: AgentRun, tool: String, key: String): JSONObject? = db.rawQuery("""
        SELECT call_id, result FROM harness_call WHERE run_id=? AND name=? AND reuse_key=?
        ORDER BY sequence DESC LIMIT 1
    """.trimIndent(), arrayOf(run.id, tool, key)).use { receipt ->
        if (!receipt.moveToFirst()) return@use null
        val original = JSONObject(receipt.getString(1))
        JSONObject().put("status", "reused").put("previous_call_id", receipt.getString(0)).apply {
            for (field in listOf("query", "query_range", "more_matches")) put(field, original.opt(field))
        }
    }

    suspend fun pause(context: Context, source: CardRecord, reason: String, reasoningSummary: String = "") = locked(context) { db ->
        db.inTransaction {
            val root = RecordStorage.metadata(context, source.id) ?: return@inTransaction
            if (root.optInt("revision") != source.revision || root.optString("aiState") != "pending" ||
                root.optBoolean("archived") || !sessionOpenLocked(context, db, source.agentSessionId)) return@inTransaction
            val existing = findLocked(db, source.id)
            val active = existing?.takeIf { it.state == RunState.RUNNING && it.sourceRevision == source.revision }
                ?: attachLocked(context, db, source)
            val automatic = AgentExecutionPreferences.isAutomatic(context)
            settleLocked(context, db, active, if (automatic) RunState.FAILED else RunState.PAUSED,
                if (automatic) appText(R.string.chat_automatic_interrupted) else reason, reasoningSummary = reasoningSummary)
        }
    }

    private fun isContinuing(context: Context, run: AgentRun): Boolean =
        RecordStorage.metadata(context, run.sourceId)?.optBoolean(CONTINUATION) == true ||
            run.proposal?.let { run.inputCount > it.getInt("input_count") } == true

    suspend fun finishInput(context: Context, source: CardRecord, message: String) = locked(context) { db ->
        db.inTransaction {
            val root = RecordStorage.metadata(context, source.id) ?: return@inTransaction
            if (root.optInt("revision") != source.revision || root.optString("aiState") !in setOf("pending", "awaiting_model", "needs_confirmation")) return@inTransaction
            root.put("aiState", "pending")
            RecordStorage.persist(context, source.id, root)
            val run = attachLocked(context, db, checkNotNull(RecordStorage.read(context, source.id)))
            val continuing = isContinuing(context, run) && !AgentExecutionPreferences.isAutomatic(context)
            settleLocked(context, db, run, if (continuing) RunState.PAUSED else RunState.COMPLETED, message,
                responseCompleted = false)
        }
    }

    suspend fun settleResponse(context: Context, run: AgentRun, decision: JSONObject,
        reasoningSummary: String) = locked(context) { db ->
        db.inTransaction {
            val active = requireActiveLocked(context, db, run)
            check(active.proposal == null) { "仍有未解决授权提案，请先等待用户处理" }
            check(!db.rawQuery("SELECT 1 FROM harness_call WHERE run_id=? AND result IS NULL LIMIT 1", arrayOf(run.id))
                .use { it.moveToFirst() }) { "还有未执行工具，不能提前结束" }
            val reason = decision.getString("endReason")
            val automatic = AgentExecutionPreferences.isAutomatic(context)
            val partial = decision.getString("message")
            val state = when (reason) {
                "tool_limit", "max_output_tokens" -> if (automatic) RunState.CANCELLED else RunState.PAUSED
                else -> RunState.COMPLETED
            }
            val message = when (reason) {
                "max_output_tokens" -> listOf(partial, appText(R.string.chat_output_limited)).filter(String::isNotBlank).joinToString("\n\n")
                "tool_limit" -> if (automatic) {
                    val summary = partial.takeUnless { it == appText(R.string.chat_budget_paused) }.orEmpty()
                    listOf(appText(R.string.chat_automatic_budget_stopped), summary).filter(String::isNotBlank).joinToString("\n\n").take(12_000)
                } else partial
                else -> partial
            }
            val event = JSONObject().put("turn_end", reason).put("responseRoute", decision.getString("responseRoute"))
                .put("output", decision.getJSONArray("items"))
            attachRequestContext(db, run, decision, event)
            appendLocked(db, run.sessionId, run.id, event)
            settleLocked(context, db, active, state, message, reasoningSummary = reasoningSummary, endReason = reason)
            state
        }
    }

    suspend fun fail(context: Context, run: AgentRun, message: String, reasoningSummary: String = "",
        retryable: Boolean = true): RunState = locked(context) { db ->
        db.inTransaction {
            val active = requireActiveLocked(context, db, run)
            val canResume = retryable && !AgentExecutionPreferences.isAutomatic(context) && isContinuing(context, active)
            val state = if (canResume) RunState.PAUSED else RunState.FAILED
            settleLocked(context, db, active, state, message, reasoningSummary = reasoningSummary)
            state
        }
    }

    private fun completedStepsLocked(db: SQLiteDatabase, run: AgentRun): List<ConversationToolStep> = db.rawQuery("""
        SELECT json_extract(payload, '$.toolStep') FROM harness_event
        WHERE session_id=? AND run_id=? AND json_extract(payload, '$.toolStepRevision')=CAST(? AS INTEGER)
        ORDER BY position
    """.trimIndent(), arrayOf(run.sessionId, run.id, run.sourceRevision.toString())).use { cursor ->
        buildList { while (cursor.moveToNext()) add(ConversationToolStep.fromJson(JSONObject(cursor.getString(0)))) }
    }

    fun settleLocked(context: Context, db: SQLiteDatabase, run: AgentRun, state: RunState, message: String,
        clarificationOptions: List<String> = emptyList(),
        questionId: String? = null,
        questions: JSONArray? = null,
        responseCompleted: Boolean = state == RunState.COMPLETED || state == RunState.WAITING_USER,
        reasoningSummary: String = "",
        endReason: String? = null,
    ) {
        val toolSteps = completedStepsLocked(db, run)
        val root = checkNotNull(RecordStorage.metadata(context, run.sourceId))
        val waiting = state in setOf(RunState.WAITING_USER, RunState.PAUSED)
        if (!waiting) resolvePendingLocked(db, run, "cancelled", message)
        val confirmation = if (!waiting) root.optJSONObject("operationConfirmation")?.optString("callId")
            ?: root.optJSONObject("intakeReview")?.optString("questionId")?.substringAfter(':', "") else null
        if (!waiting && confirmation != null) db.execSQL("UPDATE harness_run SET proposal = NULL WHERE id = ?", arrayOf(run.id))
        root.put("aiState", if (waiting) "needs_confirmation" else "ready")
            .put("archived", !waiting).put("conversationOnly", !waiting)
            .put("vectorEligible", false).put("revision", root.optInt("revision") + 1)
            .put("executionResult", message).put("aiError", "")
        if (state != RunState.PAUSED) clearChatContinuation(root)
        if (waiting) root.put("intakeReview", JSONObject().put("question", message).put("issue", "other").apply {
            if (state == RunState.WAITING_USER && questionId != null) {
                put("questionId", questionId)
                if (questions != null) put("questions", questions)
                if (clarificationOptions.isNotEmpty()) put("options", JSONArray(clarificationOptions))
            }
        })
        else {
            root.remove("intakeReview")
            root.remove("operationConfirmation")
            root.remove("harnessListening")
        }
        RecordStorage.persist(context, run.sourceId, root)
        db.execSQL("UPDATE harness_run SET state = ?, source_revision = ?, updated_at = ? WHERE id = ?",
            arrayOf(state.name, root.getInt("revision"), System.currentTimeMillis(), run.id))
        if (message.isNotBlank() || toolSteps.isNotEmpty()) appendLocked(db, run.sessionId, run.id, JSONObject()
            .put("role", "assistant").put("content", message).put("responseCompleted", responseCompleted && message.isNotBlank()).apply {
                if (!waiting) put("taskEnded", true)
                if (endReason != null) put("endReason", endReason)
                if (reasoningSummary.isNotBlank() || toolSteps.isNotEmpty()) put("processId", "${run.sourceId}:${run.sourceRevision}")
                if (reasoningSummary.isNotBlank()) put("reasoningSummary", reasoningSummary)
                if (toolSteps.isNotEmpty()) put("toolSteps", JSONArray(toolSteps.map(ConversationToolStep::json)))
                if (!confirmation.isNullOrBlank()) {
                    put("toolResolution", JSONObject().put("callId", confirmation).put("status", "cancelled"))
                }
            })
        RecordStorage.markChanged(context, run.sourceId)
    }

    fun appendLocked(db: SQLiteDatabase, session: String, run: String, event: JSONObject) {
        db.execSQL("INSERT INTO harness_event(session_id, run_id, payload) VALUES (?, ?, ?)", arrayOf(session, run, JSONObject(event.toString()).apply { if (!has("at")) put("at", System.currentTimeMillis()) }.toString()))
        ConversationVectors.changes.value++
    }

    fun proposeLocked(context: Context, db: SQLiteDatabase, run: AgentRun, call: ToolCall,
        plan: JSONObject, changes: List<String>): ToolResult {
        val session = com.locusable.admh.domain.authorization.ConfirmationSession.current
        val expires = System.currentTimeMillis() + 300_000
        val summary = JSONArray(changes)
        val proposal = JSONObject().put("plan", plan).put("call_id", call.id).put("session", session)
            .put("expires_at", expires).put("input_count", run.inputCount).put("explicit_approval", true)
        db.execSQL("UPDATE harness_run SET proposal = ? WHERE id = ?", arrayOf(proposal.toString(), run.id))
        val root = checkNotNull(RecordStorage.metadata(context, run.sourceId))
        root.put("operationConfirmation", JSONObject().put("session", session).put("expiresAt", expires)
            .put("harness", true).put("callId", call.id).put("changes", summary))
        RecordStorage.persist(context, run.sourceId, root)
        return ToolResult(JSONObject().put("status", "awaiting_user").put("changes", summary), RunState.WAITING_USER)
    }

    fun eventsLocked(db: SQLiteDatabase, session: String): JSONArray = db.rawQuery(
        "SELECT position, payload, run_id FROM harness_event WHERE session_id = ? ORDER BY position", arrayOf(session)
    ).use { cursor -> JSONArray().apply { while (cursor.moveToNext()) put(JSONObject(cursor.getString(1))
        .put("journal_position", cursor.getLong(0)).put("journal_run_id", cursor.getString(2))) } }

    fun currentSessionLocked(context: Context): String? = RecordStorage.database(context).readableDatabase.rawQuery(
        "SELECT id FROM harness_session WHERE closed_at IS NULL AND created_at > ? ORDER BY created_at DESC LIMIT 1",
        arrayOf(closedAt(context).toString())).use { if (it.moveToFirst()) it.getString(0) else null }

    fun visibleMessagesLocked(context: Context): List<SessionMessage> {

        val db = RecordStorage.database(context).readableDatabase
        val session = db.rawQuery("SELECT id FROM harness_session WHERE closed_at IS NULL AND created_at > ? ORDER BY created_at DESC LIMIT 1", arrayOf(closedAt(context).toString())).use {
            if (it.moveToFirst()) it.getString(0) else return emptyList()
        }
        val events = eventsLocked(db, session)
        val references = linkedMapOf<String, NoteReference>()
        var referenceRun = ""
        return (0 until events.length()).mapNotNull { index -> events.getJSONObject(index).let { event ->
            val role = event.optString("role")
            val eventRun = event.getString("journal_run_id")
            if (referenceRun != eventRun) { references.clear(); referenceRun = eventRun }
            if (role == "tool") {
                val output = runCatching { JSONObject(event.getString("content")) }.getOrNull()
                if (output?.optString("status") in setOf("ok", "committed")) {
                    val memoryIds = mutableListOf<String>()
                    if (event.optString("tool") == "read_memory") output?.optString("id")?.let(memoryIds::add)
                    output?.optJSONArray("memories")?.let { memories ->
                        for (i in 0 until memories.length()) memoryIds.add(memories.getJSONObject(i).getString("id"))
                    }
                    memoryIds.forEach { id -> com.locusable.admh.data.memory.MemoryStore.read(db, id)?.let { memory ->
                        val time = java.time.Instant.ofEpochMilli(memory.startedAt).atZone(java.time.ZoneId.systemDefault())
                            .format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm"))
                        references["memory:$id"] = NoteReference(id, time, memory = true)
                    } }
                    val ids = mutableListOf<String>()
                    if (event.optString("tool") == "read_note") output?.optString("id")?.let(ids::add)
                    output?.optJSONArray("notes")?.let { notes ->
                        for (noteIndex in 0 until notes.length()) notes.getJSONObject(noteIndex).optString("id").takeIf { it.isNotBlank() }?.let(ids::add)
                    }
                    ids.forEach { id -> RecordStorage.read(context, id)?.takeIf { it.intakeComplete }?.let { note ->
                        references[id] = NoteReference(id, note.title.ifBlank { note.text }.take(80))
                    } }
                }
            }
            if (role == "user" || role == "assistant" && !event.has("responseItems")) {
                val text = if (role == "user") event.optString("content") else ConversationHistory.assistantText(event)
                text.takeIf { it.isNotBlank() }?.let {
                    SessionMessage(it, role == "user", if (role == "assistant") references.values.toList() else emptyList())
                }
            } else null
        } }
    }

    private fun resolvePendingLocked(db: SQLiteDatabase, run: AgentRun, status: String, message: String) {
        val calls = db.rawQuery("SELECT call_id, name FROM harness_call WHERE run_id = ? AND result IS NULL ORDER BY sequence", arrayOf(run.id)).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1)) }
        }
        for ((id, name) in calls) {
            val result = ToolBatch.closedResult(status, message)
            db.execSQL("UPDATE harness_call SET result = ? WHERE run_id = ? AND call_id = ?", arrayOf(result.toString(), run.id, id))
            appendLocked(db, run.sessionId, run.id, AgentTranscript.toolResult(id, name, result))
        }
    }

    suspend fun cancel(context: Context, source: CardRecord): Boolean = locked(context) { db ->
        db.inTransaction {
            val root = RecordStorage.metadata(context, source.id) ?: return@inTransaction false
            if (root.optInt("revision") != source.revision || root.optBoolean("archived")) return@inTransaction false
            val message = "任务已取消，已完成的笔记修改保留。"
            var run = findLocked(db, source.id)
            if (run == null) {
                val session = root.getString("harnessSessionId")
                if (!sessionOpenLocked(context, db, session)) return@inTransaction false
                val id = UUID.randomUUID().toString()
                val turns = root.optJSONArray("conversationTurns") ?: JSONArray().put(JSONObject().put("text", root.getString("text")))
                val now = System.currentTimeMillis()
                db.execSQL("""INSERT INTO harness_run
                    (id, session_id, source_id, source_revision, input_count, state, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, 'RUNNING', ?, ?)""", arrayOf(id, session, source.id, source.revision, turns.length(), now, now))
                for (index in 0 until turns.length()) appendLocked(db, session, id,
                    JSONObject().put("role", "user").put("content", turns.getJSONObject(index).getString("text")))
                run = checkNotNull(findLocked(db, source.id))
            }
            resolvePendingLocked(db, run, "cancelled", message)
            settleLocked(context, db, run, RunState.CANCELLED, message)
            db.execSQL("UPDATE harness_run SET proposal = NULL WHERE id = ?", arrayOf(run.id))
            true
        }
    }

    private fun sessionOpenLocked(context: Context, db: SQLiteDatabase, id: String): Boolean = db.rawQuery(
        "SELECT 1 FROM harness_session WHERE id = ? AND closed_at IS NULL AND created_at > ?", arrayOf(id, closedAt(context).toString())
    ).use { it.moveToFirst() }

    suspend fun <T> locked(context: Context, block: (SQLiteDatabase) -> T): T = locked(context, "session", block)

    suspend fun <T> locked(context: Context, operation: String, block: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) {
        val queuedAt = android.os.SystemClock.elapsedRealtime()
        RecordStorage.mutex.withLock {
            val startedAt = android.os.SystemClock.elapsedRealtime()
            try {
                block(RecordStorage.database(context).writableDatabase)
            } finally {
                val waitMs = startedAt - queuedAt
                val holdMs = android.os.SystemClock.elapsedRealtime() - startedAt
                if (waitMs >= 500 || holdMs >= 500) {
                    android.util.Log.w("AdmhDatabase", "$operation wait_ms=$waitMs hold_ms=$holdMs")
                }
            }
        }
    }

    suspend fun <T> read(context: Context, block: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) {
        block(RecordStorage.database(context).readableDatabase)
    }

    suspend fun <T> readSnapshot(context: Context, block: (SQLiteDatabase) -> T): T {
        if (android.os.Build.VERSION.SDK_INT < 35) return locked(context, "read-snapshot", block)
        return read(context) { db ->
            db.beginTransactionReadOnly()
            try {
                block(db).also { db.setTransactionSuccessful() }
            } finally {
                db.endTransaction()
            }
        }
    }
}
