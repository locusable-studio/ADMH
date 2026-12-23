package com.locusable.admh.application.memory

import com.locusable.admh.data.memory.ChatPlan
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
    private val outcomes = mutableListOf<Outcome>()
    var history: List<JournalMessage>? = null
    var now: ZonedDateTime? = null
    val planned get() = tasks.size > 1
    val index get() = outcomes.size
    val size get() = tasks.size
    val current get() = tasks[index]
    val finished get() = index == size
    val hasNext get() = index + 1 < size

    fun checklist(questionId: Long): ChatPlan? {
        if (!planned) return null
        return ChatPlan(questionId, tasks, outcomes.map {
            when (it.status) {
                "applied", "answered" -> ChatPlan.Result.DONE
                "cancelled" -> ChatPlan.Result.SKIPPED
                else -> ChatPlan.Result.FAILED
            }
        })
    }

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

    // A recovered plan is for navigation only. Never persist a proposal or its authorization.
    fun checkpoint(): JSONObject = JSONObject()
        .put("tasks", if (planned) JSONArray(tasks) else null)
        .put("completed", JSONArray(outcomes.map { it.status })).put("now", now?.toString())

    fun state(): JSONObject? {
        if (!planned && outcomes.isEmpty() && clarification == null) return null
        return JSONObject().put("tasks", JSONArray(tasks.mapIndexed { i, text ->
            val result = outcomes.getOrNull(i)
            JSONObject().put("number", i + 1).put("action", text)
                .put("clarification",clarification?.takeIf { i == index })
                .put("status", result?.status ?: if (i == index) "in_progress" else "pending")
                .put("result", result?.result)
        }))
    }

    fun planner(started: (Int) -> Unit) = ToolDefinition(
        JsonSchema.obj("tasks" to JsonSchema.array(JsonSchema.string().put("minLength", 1).put("maxLength", MAX_TASK_LENGTH))
            .put("minItems", 2).put("maxItems", MAX_TASKS)),
        "先加载 task_planning 技能。提交任务清单，已有清单时只提交当前项细分出的任务。"
    ) { args ->
        val parts = args.getJSONArray("tasks")
        val entries = List(parts.length()) { parts.getString(it).trim() }
        require(entries.size >= 2 && size - 1 + entries.size <= MAX_TASKS) { "每项只处理一个对象，任务清单限 2 至 $MAX_TASKS 项。" }
        require(entries.all { it.isNotEmpty() && it.length <= MAX_TASK_LENGTH }) { "请简述每项具体任务。" }
        val revised = tasks.take(index) + entries + tasks.drop(index + 1)
        require(revised.distinct().size == revised.size) { "计划中有重复任务，请合并或区分对象。" }
        tasks = revised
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
            val plan = saved.optJSONArray("tasks")
            if (plan != null) {
                require(plan.length() in 2..MAX_TASKS)
                tasks = List(plan.length(), plan::getString)
            } else if (saved.optBoolean("planned")) {
                // Pending turns saved before semantic planning used offsets in the user message.
                val ranges = saved.getJSONArray("ranges")
                require(ranges.length() in 2..MAX_TASKS)
                tasks = List(ranges.length()) { i ->
                    val span = ranges.getJSONArray(i)
                    question.substring(span.getInt(0), span.getInt(1))
                }
            }
            val done = saved.getJSONArray("completed")
            require(done.length() < tasks.size)
            repeat(done.length()) { complete(Outcome(done.getString(it),"")) }
            now = saved.optString("now").takeIf(String::isNotEmpty)?.let(ZonedDateTime::parse)
        }

        private const val MAX_TASKS = 12
        private const val MAX_TASK_LENGTH = 240
        const val PLAN = "plan_tasks"
    }
}
