package com.locusable.admh.application.memory

import com.locusable.admh.data.memory.ChatPlan
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZonedDateTime

/** One user message. Only the application advances a task after its actual outcome is known. */
internal class JournalTurn(val question: String, val autoApplyAtSend: Boolean = false) {
    var session: ChatSession? = null
    val sources = ChatSources { history?.linkedEntries.orEmpty() }
    // Dependencies use the same one-based numbers as the model. A single unplanned
    // request and old checkpoints have no declared result type.
    private data class Task(val action: String, val kind: String? = null,
        val dependencies: Set<Int> = emptySet(), val intent: String? = null) {
        fun json() = JSONObject().put("action", action).put("kind",kind)
            .put("depends_on",JSONArray(dependencies.toList())).put("intended_change",intent)
    }
    private var tasks = listOf(Task(question))
    private val outcomes = mutableListOf<Outcome>()
    var history: ChatContext? = null
    var now: ZonedDateTime? = null
    val planned get() = tasks.size > 1
    val index get() = outcomes.size
    val size get() = tasks.size
    val current get() = tasks[index].action
    val readOnly get() = tasks[index].kind == "answer"
    val blockedBy get() = tasks[index].dependencies.firstOrNull {
        outcomes[it - 1].status !in setOf("applied","unchanged","answered")
    }
    val finished get() = index == size
    val hasNext get() = index + 1 < size

    fun checklist(questionId: Long): ChatPlan? {
        if (!planned) return null
        return ChatPlan(questionId, tasks.map { it.action }, outcomes.map {
            when (it.status) {
                "applied", "answered", "unchanged" -> ChatPlan.Result.DONE
                "cancelled" -> ChatPlan.Result.SKIPPED
                else -> ChatPlan.Result.FAILED
            }
        })
    }

    fun validateAnswer(args: JSONObject, unchanged: Boolean = false, clarifying: Boolean = false) {
        if (size > 1 || args.has("task_number")) {
            require(args.optInt("task_number") == index + 1) { "请仅提交当前第 ${index + 1} 项，填写对应 task_number。" }
        }
        val writing = args.optString("action_id").isNotBlank()
        val failed = args.optBoolean("task_failed")
        require(!writing || !failed && !readOnly) { "查询或失败项不能提交写入。" }
        require(writing || args.optString("applied_answer").isBlank()) { "写入结果必须附上本项有效的 action_id。" }
        require(tasks[index].kind != "write" || writing || failed || unchanged || clarifying) {
            "本项要求实际写入，查询和核对不能完成它。请提交本项的 action_id，无法执行时填 task_failed=true 并说明原因。"
        }
    }

    var clarification: String? = null
        private set

    fun clarify(text: String) {
        require(!finished && text.isNotBlank())
        history = null
        clarification = text
    }

    // A recovered plan is for navigation only. Never persist a proposal or its authorization.
    fun checkpoint(): JSONObject = JSONObject()
        .put("tasks", if (planned) JSONArray(tasks.map { it.json() }) else null)
        .put("completed", JSONArray(outcomes.map { it.status })).put("now", now?.toString())

    fun state(): JSONObject? {
        if (!planned && outcomes.isEmpty() && clarification == null) return null
        return JSONObject().put("tasks", JSONArray(tasks.mapIndexed { i, task ->
            val result = outcomes.getOrNull(i)
            val row = task.json().put("number", i + 1)
                .put("clarification",clarification?.takeIf { i == index })
                .put("status", result?.status ?: if (i == index) "in_progress" else "pending")
                .put("result", result?.result)
                .put("applied_action", result?.appliedAction)
            if (result != null) {
                if (result.truncated) row.put("result_truncated",true)
                val links = result.links.take(10).mapNotNull { sources.blockCode(it) ?: history?.linkedCode(it) }
                if (links.isNotEmpty()) row.put("linked_entries",JSONArray(links))
                if (links.size < result.links.size) row.put("links_incomplete",true)
            }
            row
        }))
    }

    fun planner(prepared: () -> Map<String,String> = { emptyMap() }, started: (Int) -> Unit) = ToolDefinition(
        JsonSchema.obj("tasks" to JsonSchema.array(JsonSchema.obj(
            "action" to JsonSchema.string().put("minLength",1).put("maxLength", MAX_TASK_LENGTH),
            "kind" to JsonSchema.string("answer","write"),
            "depends_on" to JsonSchema.array(JSONObject().put("type","integer").put("minimum",1))
                .put("description","必须成功的前项，按本次提交的数组从 1 编号。独立项省略。"),
            "prepared_id" to JsonSchema.string().put("description","拆解前已有方案时对应的 action_id，仅标明目标，拆解后失效。"),
            required=listOf("action","kind")))
            .put("minItems", 2).put("maxItems", MAX_TASKS)),
        "先加载 task_planning 技能。提交任务清单，已有清单时只提交当前项细分出的任务。"
    ) { args ->
        val parts = args.getJSONArray("tasks")
        require(parts.length() >= 2 && size - 1 + parts.length() <= MAX_TASKS) { "每项只处理一个对象，任务清单限 2 至 $MAX_TASKS 项。" }
        val parent = tasks[index]
        val pending = prepared().toMutableMap()
        val entries = List(parts.length()) { i ->
            val row = parts.getJSONObject(i)
            val kind = row.getString("kind")
            require(kind == "answer" || kind == "write" && !readOnly) { "查询任务不能细分出写入。" }
            val intent = if (row.has("prepared_id")) {
                require(kind == "write") { "已有修改方案只能对应写入项。" }
                requireNotNull(pending.remove(row.getString("prepared_id"))) { "请为每个修改方案指定不同的有效 prepared_id。" }
            } else if (kind == "write" && parent.kind == "write") parent.intent ?: parent.action else null
            val dependencies = row.dependencies(i).map { it + index }
            Task(row.getString("action").trim(),kind,parent.dependencies + dependencies,intent)
        }
        require(pending.isEmpty()) { "尚未覆盖的修改方案：$pending。逐项核对原请求，用 prepared_id 指明对应写入，不能替换成查询或据此扩大授权。" }
        require(parent.kind != "write" || entries.any { it.kind == "write" }) { "细分必须保留原写入目标。" }
        require(entries.all { it.action.length in 1..MAX_TASK_LENGTH }) { "请简述每项具体任务。" }
        // Later tasks that required the original goal now require all its parts.
        val tail = tasks.drop(index + 1).map { task ->
            task.copy(dependencies = task.dependencies.flatMapTo(linkedSetOf()) { number ->
                when {
                    number <= index -> listOf(number)
                    number == index + 1 -> (index + 1)..(index + entries.size)
                    else -> listOf(number + entries.size - 1)
                }
            })
        }
        val revised = tasks.take(index) + entries + tail
        require(revised.distinctBy { it.action }.size == revised.size) { "计划中有重复任务，请合并或区分对象。" }
        tasks = revised
        started(size)
        requireNotNull(state())
    }

    data class Outcome(val status: String, val result: String, val appliedAction: String? = null,
        val links: List<String> = emptyList(), val truncated: Boolean = false)

    fun complete(outcome: Outcome) {
        check(!finished)
        check(when (outcome.status) {
            "answered" -> tasks[index].kind != "write" && blockedBy == null
            "applied", "unchanged" -> !readOnly && blockedBy == null
            "failed", "cancelled" -> true
            else -> false
        })
        clarification = null
        outcomes.add(outcome.copy(result = outcome.result.take(800),truncated = outcome.result.length > 800,
            links = if (outcome.status in setOf("answered","applied","unchanged")) outcome.links else emptyList()))
    }

    suspend fun runPending(execute: suspend (JournalTurn) -> Outcome?) {
        while (!finished) {
            currentCoroutineContext().ensureActive()
            val result = execute(this) ?: return
            complete(result)
        }
    }

    companion object {
        private fun JSONObject.dependencies(previous: Int): Set<Int> {
            val numbers = optJSONArray("depends_on") ?: return emptySet()
            return List(numbers.length(),numbers::getInt).toSet().also {
                require(it.all { number -> number in 1..previous }) { "只能依赖本次清单中排在自己前面的任务。" }
            }
        }

        fun resume(question: String, saved: JSONObject, autoApplyAtSend: Boolean = false,
            receipts: List<Outcome> = emptyList()): JournalTurn = JournalTurn(question, autoApplyAtSend).apply {
            val plan = saved.optJSONArray("tasks")
            if (plan != null) {
                require(plan.length() in 2..MAX_TASKS)
                tasks = List(plan.length()) { i ->
                    val row = plan.optJSONObject(i)
                    if (row == null) Task(plan.getString(i))
                    else Task(row.getString("action"),row.optString("kind").ifBlank { null },
                        row.dependencies(i),row.optString("intended_change").ifBlank { null })
                }
            } else if (saved.optBoolean("planned")) {
                // Pending turns saved before semantic planning used offsets in the user message.
                val ranges = saved.getJSONArray("ranges")
                require(ranges.length() in 2..MAX_TASKS)
                tasks = List(ranges.length()) { i ->
                    val span = ranges.getJSONArray(i)
                    Task(question.substring(span.getInt(0), span.getInt(1)))
                }
            }
            val done = saved.getJSONArray("completed")
            require(done.length() < tasks.size)
            repeat(done.length()) { i ->
                val status = done.getString(i)
                complete(receipts.getOrNull(i)?.takeIf { it.status == status } ?: Outcome(status,""))
            }
            now = saved.optString("now").takeIf(String::isNotEmpty)?.let(ZonedDateTime::parse)
        }

        private const val MAX_TASKS = 12
        private const val MAX_TASK_LENGTH = 240
        const val PLAN = "plan_tasks"
    }
}
