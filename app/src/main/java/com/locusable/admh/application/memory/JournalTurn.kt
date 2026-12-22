package com.locusable.admh.application.memory

import com.locusable.admh.data.memory.JournalMessage
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZonedDateTime

/** One user message. Only the application advances a task after its actual outcome is known. */
internal class JournalTurn(val question: String, val autoApplyAtSend: Boolean = false) {
    val sources = ChatSources()
    private var tasks = listOf(question)
    private var actions = listOf("")
    private val outcomes = mutableListOf<Outcome>()
    var history: List<JournalMessage>? = null
    var now: ZonedDateTime? = null
    var planned = false
        private set
    val index get() = outcomes.size
    val size get() = tasks.size
    val current get() = tasks[index]
    val action get() = actions[index]
    val finished get() = index == size
    val hasNext get() = index + 1 < size

    fun validateAnswer(args: JSONObject) {
        if (size > 1 || args.has("task_number")) {
            require(args.optInt("task_number") == index + 1) { "请仅提交当前第 ${index + 1} 项，填写对应 task_number。" }
        }
    }

    var clarification: String? = null
        private set

    fun clarify(text: String) {
        require(!finished && text.isNotBlank())
        clarification = text
    }

    // Persist positions in the original message, never a runnable proposal or an authorization.
    fun checkpoint(): JSONObject {
        var from = 0
        val ranges = tasks.map { task ->
            val start = question.indexOf(task,from)
            check(start >= 0)
            from = start + task.length
            JSONArray().put(start).put(from)
        }
        return JSONObject().put("ranges",JSONArray(ranges)).put("planned",planned)
            .put("completed",JSONArray(outcomes.map { it.status })).put("now",now?.toString())
    }

    fun state(): JSONObject? {
        if (!planned && outcomes.isEmpty() && clarification == null) return null
        return JSONObject().put("tasks", JSONArray(tasks.mapIndexed { i, text ->
            val result = outcomes.getOrNull(i)
            JSONObject().put("number", i + 1).put("request", text)
                .put("action", actions[i].takeIf(String::isNotBlank))
                .put("clarification",clarification?.takeIf { i == index })
                .put("status", result?.status ?: if (i == index) "in_progress" else "pending")
                .put("result", result?.result)
        }))
    }

    fun planner(started: (Int) -> Unit) = ToolDefinition(
        JsonSchema.obj("tasks" to JsonSchema.array(JsonSchema.string().put("minLength", 1))
            .put("minItems", 2).put("maxItems", 12),
            "actions" to JsonSchema.array(JsonSchema.string().put("minLength",1).put("maxLength",120))
                .put("description","逐项概括要做的动作和对象，补全共用动词，顺序与 tasks 一致。"),
            required=listOf("tasks")),
        "仅多个独立任务时调用。tasks 按原文顺序完整分段，保留条件、否定和连接词。actions 可补全共用动作。已有计划时仅细分当前项。"
    ) { args ->
        val source = current
        val parts = args.getJSONArray("tasks")
        val entries = List(parts.length()) { parts.getString(it).trim() }
        require(entries.size >= 2 && size - 1 + entries.size <= 12 && entries.none { it.isEmpty() })
        val labels = args.optJSONArray("actions")?.let { names ->
            require(names.length() == entries.size) { "actions 和 tasks 需要逐项对应" }
            List(names.length()) { names.getString(it).trim() }
        } ?: List(entries.size) { "" }
        // Model-selected spans must cover the entire original request in order.
        var end = 0
        for (part in entries) {
            val start = source.indexOf(part,end)
            require(start >= 0 && source.substring(end,start).isBlank()) {
                "请按顺序逐字切分，包含标点和连接词，不能遗漏或改写原文。"
            }
            end = start + part.length
        }
        require(source.substring(end).isBlank()) { "还有未列出的请求，请保留到最后一项。" }
        fun <T> List<T>.refine(values: List<T>) = take(index) + values + drop(index + 1)
        tasks = tasks.refine(entries)
        actions = actions.refine(labels)
        planned = true
        started(size)
        requireNotNull(state())
    }

    data class Outcome(val status: String, val result: String)

    fun complete(outcome: Outcome) {
        check(!finished)
        clarification = null
        outcomes.add(outcome.copy(result = outcome.result.take(800)))
    }

    suspend fun runPending(execute: suspend (JournalTurn) -> Outcome?) {
        while (!finished) {
            currentCoroutineContext().ensureActive()
            val result = execute(this) ?: return
            complete(result)
        }
    }

    companion object {
        fun resume(question: String, saved: JSONObject, autoApplyAtSend: Boolean = false): JournalTurn = JournalTurn(question, autoApplyAtSend).apply {
            val ranges = saved.getJSONArray("ranges")
            require(ranges.length() in 1..12)
            tasks = List(ranges.length()) { i ->
                val span = ranges.getJSONArray(i)
                question.substring(span.getInt(0),span.getInt(1))
            }
            actions = List(tasks.size) { "" }
            planned = saved.getBoolean("planned")
            val done = saved.getJSONArray("completed")
            require(done.length() < tasks.size)
            repeat(done.length()) { complete(Outcome(done.getString(it),"")) }
            now = saved.optString("now").takeIf(String::isNotEmpty)?.let(ZonedDateTime::parse)
        }

        const val PLAN = "plan_tasks"
    }
}
