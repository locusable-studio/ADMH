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
    private var starts = listOf(0)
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
    private val multipleRequests = multi.containsMatchIn(question) ||
        (operation.containsMatchIn(question) && conjunction.containsMatchIn(question))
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

    var clarification: String? = null
        private set

    fun clarify(text: String) {
        require(!finished && text.isNotBlank())
        clarification = text
    }

    fun writeRequest(): String {
        val preceding = question.substring(0,starts[index])
        if (indirect.containsMatchIn(preceding) || openQuote.containsMatchIn(preceding) ||
            introduction.containsMatchIn(preceding)) return ""
        val part = current.replaceFirst(prefix, "").trim()
        return if (index > 0 && deletionCount(question) == size && !operation.containsMatchIn(part)) "删除$part" else part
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

    fun planner(mustSplit: () -> Boolean = { false }, started: (Int) -> Unit) = ToolDefinition(
        JsonSchema.obj("tasks" to JsonSchema.array(JsonSchema.string().put("minLength", 1))
            .put("minItems", 1).put("maxItems", 12),
            "actions" to JsonSchema.array(JsonSchema.string().put("minLength",1).put("maxLength",120))
                .put("description","逐项概括要做的动作和对象，补全共用动词，顺序与 tasks 一致。"),
            required=listOf("tasks")),
        "按原话顺序切分当前请求，tasks 完整保留条件和否定。多个对象分别操作时每个对象一项。删除甲和乙填 [\"删除甲\",\"乙\"]，actions 填 [\"删除甲\",\"删除乙\"]。合并甲和乙、比较甲乙或一次查询只列一项。已有计划时只能细分当前项。"
    ) { args ->
        val source = current
        val parts = args.getJSONArray("tasks")
        val entries = List(parts.length()) { parts.getString(it).trim() }
        require(entries.isNotEmpty() && size - 1 + entries.size <= 12 && entries.none { it.isEmpty() })
        val labels = args.optJSONArray("actions")?.let { names ->
            require(names.length() == entries.size) { "actions 和 tasks 需要逐项对应" }
            List(names.length()) { names.getString(it).trim() }
        } ?: List(entries.size) { "" }
        val positions = mutableListOf<Int>()
        var end = 0
        for ((number, part) in entries.withIndex()) {
            val start = source.indexOf(part, end)
            require(start >= 0 && separator.matches(source.substring(end, start))) {
                "tasks 按顺序照录当前请求，共用的动词只写一次。补全的动作写在 actions。"
            }
            if (number > 0) {
                require(!unfinishedNegation.containsMatchIn(source.substring(0, end))) {
                    "不要拆开否定词和它修饰的操作。"
                }
                require(boundary.containsMatchIn(source.substring(end - 1, start)) ||
                    adjacentNames.matches(source.substring(end - 1, start + 1)) ||
                    connective.containsMatchIn(part)) { "不能在一句话内部任意切分，请保留完整动作和限制条件。" }
            }
            positions.add(starts[index] + start)
            end = start + part.length
        }
        require(separator.matches(source.substring(end))) { "还有未列出的请求，请保留到最后一项。" }
        require(entries.size > 1 || !(planned || mustSplit() || numbered.containsMatchIn(source) || separateActions.containsMatchIn(source))) {
            "还有多个独立操作，请逐项拆分当前请求。"
        }
        require(entries.size >= deletionCount(source)) { "删除多个独立对象时，逐个列出，不能把多个名称放在同一项。" }
        fun <T> List<T>.refine(values: List<T>) = take(index) + values + drop(index + 1)
        tasks = tasks.refine(entries)
        starts = starts.refine(positions)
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
        const val PLAN = "plan_tasks"
        private val adjacentNames = Regex("""[」』”"]\s*[「『“"]""")
        private val operation = Regex(
            """删除|删掉|移除|清除|修改|改名|添加|新增|取消|恢复|完成|标记|\b(?:delete|remove|update|add|rename)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val conjunction = Regex("""和|与|以及|、|，|,|[」』”"]\s*[「『“"]|\band\b""", RegexOption.IGNORE_CASE)
        private val deletion = Regex(
            """(?:请|帮我|请帮我)?\s*(?:(?:删除|删掉|移除|delete\b|remove\b)\s*(.+)|(?:把|将)(.+?)(?:都|全部)?(?:删除|删掉|移除))""",
            RegexOption.IGNORE_CASE,
        )
        private val quotedName = Regex("""「[^」]+」|『[^』]+』|“[^”]+”|["][^"]+["]""")
        private val simpleName = Regex("""[\p{L}\p{N}_-]{1,80}""")

        private fun deletionCount(text: String): Int {
            val match = deletion.matchEntire(text.trim().trimEnd('。','!','！','.')) ?: return 1
            val objects = match.groupValues[1].ifBlank { match.groupValues[2] }
            val names = quotedName.findAll(objects).toList()
            if (names.isNotEmpty()) {
                return if (separator.matches(quotedName.replace(objects,""))) names.size else 1
            }
            if ('的' in objects || unfinishedNegation.containsMatchIn(objects)) return 1
            val parts = conjunction.split(objects).map(String::trim)
            return if (parts.all(simpleName::matches)) parts.size else 1
        }
        private val prefix = Regex("""^\s*(?:\d+[、.．)）]|[一二三四五六七八九十]+、|然后|另外|还有|并且|并|以及|同时|and then\b|and\b|also\b)?[\s，,]*""", RegexOption.IGNORE_CASE)
        private val indirect = Regex("""如果|假如|比如|例如|举例|假设|\b(?:if|example)\b""", RegexOption.IGNORE_CASE)
        private val openQuote = Regex("""[「“『][^」”』]*$""")
        private val introduction = Regex(
            """(?:他说|她说|比如|例如|举例|\b(?:example|said)\b|[「“『"])[\s，,：:]*(?:然后|再|并且|and then)?\s*$""",
            RegexOption.IGNORE_CASE,
        )
        private val boundary = Regex("""[，,。；;！!？?、.\n]|然后|另外|并且|顺便|再|和|与|并|以及|同时|\b(?:and|then|also)\b""", RegexOption.IGNORE_CASE)
        private val unfinishedNegation = Regex("""(?:不要|不用|无需|别|禁止|不必|\bnot)\s*$""", RegexOption.IGNORE_CASE)
        private val connective = Regex("""^(?:\d+[、.．)）]|[，,。；;！!？?、.]|然后|另外|并且|顺便|再|还有|并|以及|同时|(?:and|then|also)\b)""", RegexOption.IGNORE_CASE)
        private val multi = Regex(
            """[；;\n]|[。？！?!，,]\s*(?:再|还|并|接着|最后|也|帮我|请|把|给|查|记)""" +
                """|然后|并且|另外|顺便|还有一|同时|两件事|先.+再|(?:并|再|以及|和)(?:帮|加|添|增|记|查|删|改|找|给|把|合并)""" +
                """|[2二][、.．)）](?!\d)|\b(?:and then|also|and (?:find|show|add|rename|delete|save|check|tell|update|list))\b""",
            RegexOption.IGNORE_CASE,
        )
        private val separateActions = Regex(
            """(?:查|找|搜|读|改|删|记下|添加|新增).+?(?:然后|另外|顺便|再|并且|[；;])\s*(?:帮我|请|再|先)?(?:查|找|搜|读|改|删|记下|添加|新增|把)""" +
                """|\b(?:find|show|read|list|change|delete|save|add)\b.+?\band (?:then )?(?:find|show|read|list|change|delete|save|add)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val numbered = Regex("""(?:^|\s|[：:])1[、.．)）]\D[\s\S]*?(?:\s|[，,；;。])2[、.．)）]\D""")
        private val separator = Regex("""(?:[\s，,。；;！!？?、.：:]|然后|另外|并且|顺便|再|和|与|并|以及|同时|and|then|also)*""", RegexOption.IGNORE_CASE)
    }
}
