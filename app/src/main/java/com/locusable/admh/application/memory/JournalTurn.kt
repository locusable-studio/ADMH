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
    private var tasks = listOf(question)
    private var starts = listOf(0)
    private val outcomes = mutableListOf<Outcome>()
    var history: List<JournalMessage>? = null
    var now: ZonedDateTime? = null
    var planned = false
        private set
    val index get() = outcomes.size
    val size get() = tasks.size
    val current get() = tasks[index]
    val finished get() = index == size
    val hasNext get() = index + 1 < size
    private val multipleRequests = multi.containsMatchIn(question)
    val needsPlan get() = !planned && multipleRequests

    fun validateAnswer(args: JSONObject) {
        require(!needsPlan) { "先调用 plan_tasks 核对全部请求。" }
        if (size > 1 || args.has("task_number")) {
            require(args.optInt("task_number") == index + 1) { "请仅提交当前第 ${index + 1} 项，填写对应 task_number。" }
        }
    }

    fun canAddNote(): Boolean {
        if (size == 1) return directNoteRequest(question)
        val preceding = question.substring(0, starts[index])
        val context = preceding.substring(preceding.indexOfLast { it in "；;。！？!?\n" } + 1)
        val request = current.replaceFirst(prefix, "").trim()
        if (indirect.containsMatchIn(context) || introduction.containsMatchIn(preceding) ||
            openQuote.containsMatchIn(preceding)) return false
        return directNoteRequest(request)
    }

    fun state(): JSONObject? {
        if (!planned) return null
        return JSONObject().put("tasks", JSONArray(tasks.mapIndexed { i, text ->
            val result = outcomes.getOrNull(i)
            JSONObject().put("number", i + 1).put("request", text)
                .put("status", result?.status ?: if (i == index) "in_progress" else "pending")
                .put("result", result?.result)
        }))
    }

    fun planner(started: (Int) -> Unit) = ToolDefinition(
        JsonSchema.obj("tasks" to JsonSchema.array(JsonSchema.string().put("minLength", 1))
            .put("minItems", 1).put("maxItems", 12)),
        "多项请求开始时调用一次。按用户原话依次切分，每个独立问题或操作一项，完整保留条件和否定，不改写、不漏字。一次查询的步骤、举例和引用不拆。确属一件事时填完整原句一项。"
    ) { args ->
        require(!planned && index == 0) { "本次任务已确定" }
        val parts = args.getJSONArray("tasks")
        val entries = List(parts.length()) { parts.getString(it).trim() }
        require(entries.size in 1..12 && entries.none { it.isEmpty() })
        val positions = mutableListOf<Int>()
        var end = 0
        for ((number, part) in entries.withIndex()) {
            val start = question.indexOf(part, end)
            require(start >= 0 && separator.matches(question.substring(end, start))) {
                "请按顺序照录 question，保留完整原话，仅在多个请求之间切分。"
            }
            if (number > 0) {
                require(!unfinishedNegation.containsMatchIn(question.substring(0, end))) {
                    "不要拆开否定词和它修饰的操作。"
                }
                require(boundary.containsMatchIn(question.substring(end - 1, start)) ||
                    connective.containsMatchIn(part)) { "不能在一句话内部任意切分，请保留完整动作和限制条件。" }
            }
            positions.add(start)
            end = start + part.length
        }
        require(separator.matches(question.substring(end))) { "还有未列出的请求，请保留到最后一项。" }
        require(entries.size > 1 || !numbered.containsMatchIn(question)) { "请逐项列出编号请求。" }
        tasks = entries
        starts = positions
        planned = true
        started(size)
        requireNotNull(state())
    }

    data class Outcome(val status: String, val result: String)

    fun complete(outcome: Outcome) {
        check(!finished)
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
        const val PLAN = "plan_tasks"
        private val prefix = Regex("""^\s*(?:\d+[、.．)）]|[一二三四五六七八九十]+、|然后|另外|还有|并且|并|以及|同时|and then\b|and\b|also\b)?[\s，,]*""", RegexOption.IGNORE_CASE)
        private val indirect = Regex("""如果|假如|比如|例如|举例|假设|\b(?:if|example)\b""", RegexOption.IGNORE_CASE)
        private val openQuote = Regex("""[「“『][^」”』]*$""")
        private val introduction = Regex(
            """(?:他说|她说|比如|例如|举例|\b(?:example|said)\b|[「“『"])[\s，,：:]*(?:然后|再|并且|and then)?\s*$""",
            RegexOption.IGNORE_CASE,
        )
        private val boundary = Regex("""[，,。；;！!？?、.\n]|然后|另外|并且|顺便|再|和|并|以及|同时|\b(?:and|then|also)\b""", RegexOption.IGNORE_CASE)
        private val unfinishedNegation = Regex("""(?:不要|不用|无需|别|禁止|不必|\bnot)\s*$""", RegexOption.IGNORE_CASE)
        private val connective = Regex("""^(?:\d+[、.．)）]|[，,。；;！!？?、.]|然后|另外|并且|顺便|再|还有|并|以及|同时|(?:and|then|also)\b)""", RegexOption.IGNORE_CASE)
        private val multi = Regex(
            """[；;\n]|[。？！?!，,]\s*(?:再|还|并|接着|最后|也|帮我|请|把|给|查|记)""" +
                """|然后|并且|另外|顺便|还有一|同时|两件事|先.+再|(?:并|再|以及|和)(?:帮|加|添|增|记|查|删|改|找|给|把|合并)""" +
                """|[2二][、.．)）](?!\d)|\b(?:and then|also|and (?:find|show|add|rename|delete|save|check|tell|update|list))\b""",
            RegexOption.IGNORE_CASE,
        )
        private val numbered = Regex("""(?:^|\s|[：:])1[、.．)）]\D[\s\S]*?(?:\s|[，,；;。])2[、.．)）]\D""")
        private val separator = Regex("""(?:[\s，,。；;！!？?、.：:]|然后|另外|并且|顺便|再|和|并|以及|同时|and|then|also)*""", RegexOption.IGNORE_CASE)
    }
}
