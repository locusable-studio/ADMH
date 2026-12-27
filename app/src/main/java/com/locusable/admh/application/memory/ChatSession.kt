package com.locusable.admh.application.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.application.agent.TaskTrace
import com.locusable.admh.application.agent.toolResult
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.tools.ToolCall
import com.locusable.admh.tools.ToolDefinition
import com.locusable.admh.tools.JsonSchema
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

/** A checkpoint contains navigation and message references, never an executable proposal. */
internal class ChatSession private constructor(
    var log: ChatLog,
    val inputs: List<JournalMessage>,
    private var reads: List<ToolCall> = emptyList(),
    private var interrupted: List<String> = emptyList(),
    private var invalidRange: Boolean = false,
) {
    suspend fun replay(tools: Map<String,ToolDefinition<JSONObject>>, lookup: JournalLookup, request: JSONObject): Set<String> {
        if (interrupted.isNotEmpty()) {
            request.put("interrupted_tools",JSONArray(interrupted))
            if (interrupted.any(JournalToolRegistry::isLookup)) lookup.incompleteRead()
        }
        if (invalidRange) {
            lookup.invalidateRange()
            invalidRange = false
        }
        val recent = ArrayDeque<JSONObject>()
        var size = 0
        for (call in reads) {
            currentCoroutineContext().ensureActive()
            val tool = tools[call.name] ?: continue
            val output = toolResult {
                JsonSchema.validate(call.name,tool.schema,call.arguments,"arguments")
                tool.execute(call.arguments)
            }
            lookup.observe(call,output)
            val item = JSONObject().put("tool",call.name).put("arguments",call.arguments)
            if (output.toString().length <= 12000) item.put("data",output)
            else item.put("truncated",true).put("query_range",output.optJSONObject("query_range"))
            recent.addLast(item)
            size += item.toString().length
            while (size > 16000 && recent.size > 1) size -= recent.removeFirst().toString().length
            if (call.name == RANGE && lookup.invalidRange) break
        }
        if (lookup.invalidRange) {
            request.put("range_invalid",true)
            recent.clear()
        }
        if (recent.isNotEmpty()) request.put("recovered_reads",JSONArray(recent.toList()))
        reads = emptyList()
        interrupted = emptyList()
        return recent.mapNotNullTo(mutableSetOf()) {
            if (it.getString("tool") in setOf("read_journal","read_todo","read_subtopic"))
                it.optJSONObject("data")?.optString("id") else null
        }
    }

    private suspend fun append(context: Context, kind: String, data: JSONObject) {
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) {
            SessionStore.locked(context) { db ->
                log = db.inTransaction { log.append(this,kind,data) }
            }
        }
    }

    suspend fun end(context: Context) = append(context,"end",JSONObject())

    fun trace(context: Context, turn: JournalTurn) = object : TaskTrace {
        override suspend fun started(calls: List<ToolCall>) {
            append(context,"dispatch",JSONObject().put("tools",JSONArray(calls.map { toolName(it) })))
        }

        override suspend fun settled(calls: List<ToolCall>, outputs: List<JSONObject>) {
            val batch = JSONArray()
            for ((index,call) in calls.withIndex()) {
                val output = outputs[index]
                val ok = !output.has("error") && !output.has("field") && !output.has("action_id")
                val entry = JSONObject().put("name",toolName(call))
                    .put("status",when {
                        output.has("action_id") -> "prepared"
                        !ok -> "failed"
                        else -> "done"
                    })
                if (ok && call.name in replayable && output.optString("status") != "already_loaded") {
                    entry.put("arguments",call.arguments)
                }
                batch.put(entry)
            }
            val event = JSONObject().put("batch",batch)
            if (calls.singleOrNull()?.name == JournalTurn.PLAN) event.put("plan",turn.checkpoint())
            append(context,"step",event)
        }
    }

    /** Called inside the same transaction that writes the reply and any journal changes. */
    fun receipt(db: SQLiteDatabase, turn: JournalTurn, row: JournalMessage, status: String): ChatLog {
        val data = messageRef(row).put("plan",turn.checkpoint())
        if (status == "review") return log.append(db,"review",data.put("stamp",JournalHistory.stamp(db)))
        data.put("status",status)
        return log.append(db,when {
            turn.hasNext -> "advance"
            turn.planned -> "summary"
            else -> "end"
        },data)
    }

    fun clarification(db: SQLiteDatabase, row: JournalMessage): ChatLog =
        log.append(db,"clarify",messageRef(row))

    suspend fun skip(context: Context, turn: JournalTurn) {
        append(context,"advance",JSONObject().put("status","cancelled").put("plan",turn.checkpoint()))
    }

    data class Restored(val turn: JournalTurn?, val review: JournalMessage? = null,
        val clarificationId: Long = 0, val summary: JournalMessage? = null, val session: ChatSession)

    companion object {
        // Only successful local lookups may keep arguments. Location queries require a fresh intent check.
        private const val RANGE = "resolve_search_date_range"
        private fun toolName(call: ToolCall) = call.name.takeIf {
            it == "answer_journal" || it in JournalToolRegistry.initial || it in JournalToolRegistry.directory
        } ?: "unknown"
        private val replayable = JournalToolRegistry.batchReads + setOf(RANGE,
            "resolve_datetime","memory_overview","read_daily_summaries","search_categories","search_category_entries")

        private fun messageRef(row: JournalMessage) = JSONObject().put("message",row.id).put("at",row.at)

        fun start(db: SQLiteDatabase, row: JournalMessage, automatic: Boolean,
            previous: List<JournalMessage> = emptyList()): JournalTurn {
            require(row.user)
            val inputs = previous + row
            val turn = JournalTurn(inputs.joinToString("\n") { it.text },automatic)
            turn.now = Instant.ofEpochMilli(row.at).atZone(ZoneId.systemDefault())
            val data = messageRef(row).put("automatic",automatic).put("plan",turn.checkpoint())
                .put("inputs",JSONArray(inputs.map { it.id }))
            turn.session = ChatSession(ChatLog.start(db,row.id,data),inputs)
            return turn
        }

        fun restore(db: SQLiteDatabase, log: ChatLog, automatic: Boolean): Restored? {
            val events = log.events(db)
            val start = events.firstOrNull()?.takeIf { it.kind == "start" }?.data ?: return null
            val latest = JournalStore.messages(db,limit=1).singleOrNull() ?: return null
            val anchor = events.last { it.data.has("message") }.data
            if (latest.id != anchor.getLong("message") || latest.at != anchor.getLong("at")) return null
            fun row(id: Long) = JournalStore.messages(db,id=id).singleOrNull()
            val ids = start.getJSONArray("inputs")
            val inputs = List(ids.length()) { row(ids.getLong(it))?.takeIf { m -> m.user } ?: return null }
            require(inputs.last().id == log.questionId)
            if (events.last().kind == "summary") {
                val plan = latest.plan ?: return null
                if (!plan.finished || plan.review || plan.aiSummary != null || plan.questionId != log.questionId) return null
                return Restored(null,summary=latest,session=ChatSession(log,inputs))
            }
            var plan = start.getJSONObject("plan")
            var review: JournalMessage? = null
            var clarification: JournalMessage? = null
            val outcomes = mutableListOf<JournalTurn.Outcome>()
            val reads = mutableListOf<ToolCall>()
            var pending = emptyList<String>()
            val discarded = mutableSetOf<String>()
            var invalidRange = false
            for ((kind,data) in events) {
                data.optJSONObject("plan")?.let { plan = it }
                when (kind) {
                    "dispatch" -> {
                        val tools = data.getJSONArray("tools")
                        pending = List(tools.length(),tools::getString)
                    }
                    "step" -> {
                        pending = emptyList()
                        val batch = data.getJSONArray("batch")
                        for (i in 0 until batch.length()) {
                            val call = batch.getJSONObject(i)
                            val name = call.getString("name")
                            val status = call.getString("status")
                            // Replay from the last failed filter. A corrected date still needs a fresh lookup.
                            if (name == RANGE && status != "done") {
                                invalidRange = true
                                reads.clear()
                            }
                            if (status == "prepared" || status == "failed" && JournalToolRegistry.isLookup(name))
                                discarded.add(name)
                            if (status != "done") continue
                            val args = call.optJSONObject("arguments") ?: continue
                            if (name in replayable) reads.add(ToolCall("resume-${reads.size}",name,args))
                        }
                    }
                    "advance","review","clarify" -> {
                        reads.clear()
                        pending = emptyList()
                        discarded.clear()
                        invalidRange = false
                        val saved = data.optLong("message").takeIf { it > 0 }?.let(::row)
                        review = null
                        when (kind) {
                            "clarify" -> clarification = saved?.takeIf { it.user } ?: return null
                            "review" -> review = saved ?: return null
                            else -> {
                                clarification = null
                                val status = data.getString("status")
                                if (status != "cancelled" && (saved == null || saved.user ||
                                    (status == "applied") != saved.committed)) return null
                                outcomes.add(JournalTurn.Outcome(status,saved?.text.orEmpty(),
                                    saved?.appliedAction,saved?.links.orEmpty()))
                            }
                        }
                    }
                }
            }
            if (review != null && (automatic || anchor.optString("stamp") != JournalHistory.stamp(db))) return null
            plan.put("completed",JSONArray(outcomes.map { it.status }))
            val turn = JournalTurn.resume(inputs.joinToString("\n") { it.text },plan,start.getBoolean("automatic"),outcomes)
            clarification?.let { turn.clarify(it.text) }
            if (RANGE in pending) reads.clear()
            val session = ChatSession(log,inputs,reads,(pending + discarded).distinct(),invalidRange || RANGE in pending)
            turn.session = session
            return Restored(turn,review,clarification?.id ?: 0,session=session)
        }
    }
}
