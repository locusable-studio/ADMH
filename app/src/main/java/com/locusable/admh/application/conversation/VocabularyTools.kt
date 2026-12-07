package com.locusable.admh.application.conversation

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.session.AgentRun
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.session.ToolResult
import com.locusable.admh.data.settings.CustomVocabulary
import com.locusable.admh.data.settings.AgentExecutionPreferences
import com.locusable.admh.data.settings.HighlightVocabulary
import com.locusable.admh.tools.ToolCall
import com.locusable.admh.ui.components.HighlightColor
import org.json.JSONArray
import org.json.JSONObject

internal class VocabularyTools(private val context: Context) {
    fun search(args: JSONObject): ToolResult {
        val list = vocabulary(args)
        val query = args.optString("query").trim()
        val offset = args.optInt("offset", 0)
        val limit = args.optInt("limit", 20)
        require(query.length <= 64 && offset in 0..500 && limit in 1..100)
        val matches = load(list).entries.filter { it.key.contains(query, ignoreCase = true) }.sortedBy { it.key }
        val page = matches.drop(offset).take(limit)
        return result("ok", list) {
            put("terms", JSONArray(page.map { term(list, it.key, it.value) }))
            put("has_more", offset + page.size < matches.size)
            put("next_offset", offset + page.size)
        }
    }

    fun change(db: SQLiteDatabase, run: AgentRun, call: ToolCall): ToolResult {
        val args = call.arguments
        val list = vocabulary(args)
        return synchronized(store(list)) {
            val terms = load(list)
            val operation = args.getString("operation")
            val before: Map<String, String>
            val after: Map<String, String>
            if (operation == "delete") {
                require(!args.has("color") && !args.has("new_term")) { "删除只需指定词表和目标词汇" }
                require(args.has("term") != args.has("terms")) { "请提供单个词条或一组词条" }
                val requested = args.optJSONArray("terms")?.let { values ->
                    require(values.length() in 1..500) { "一次可删除 1 到 500 个词条" }
                    List(values.length(), values::getString)
                } ?: listOf(args.getString("term"))
                before = requested.associate { word ->
                    val checked = checkedTerm(word)
                    val existing = requireNotNull(terms.keys.firstOrNull { sameWord(list, it, checked) }) {
                        "词汇不存在，请重新查询词表：$checked"
                    }
                    existing to terms.getValue(existing)
                }
                after = emptyMap()
            } else {
                require(!args.has("terms")) { "只有删除词汇时可提供批量词条" }
                val requested = checkedTerm(args.getString("term"))
                val existing = terms.keys.firstOrNull { sameWord(list, it, requested) }
                val color = args.optString("color").takeIf { args.has("color") }
                require(color == null || list == "highlight" && HighlightColor.entries.any { it.name == color }) { "高亮颜色无效" }
                require(operation == "edit" || !args.has("new_term")) { "只有修改词汇时可提供新名称" }
                when (operation) {
                    "create" -> {
                        val value = if (list == "highlight") color ?: HighlightColor.RED.name else ""
                        if (existing != null) {
                            require(terms[existing] == value) { "词汇已存在，请使用修改操作调整颜色" }
                            return@synchronized result("unchanged", list) { put("term", term(list, existing, value)) }
                        }
                        before = emptyMap()
                        after = mapOf(requested to value)
                    }
                    "edit" -> {
                        val previous = requireNotNull(existing) { "词汇不存在，请先查询词表" }
                        require(args.has("new_term") || color != null) { "请提供新词或颜色" }
                        val next = if (args.has("new_term")) checkedTerm(args.getString("new_term")) else previous
                        require(terms.keys.none { it != previous && sameWord(list, it, next) }) { "新词已存在" }
                        before = mapOf(previous to terms.getValue(previous))
                        after = mapOf(next to (color ?: terms.getValue(previous)))
                        if (before == after) return@synchronized result("unchanged", list) { put("term", term(list, next, after.getValue(next))) }
                    }
                    else -> error("未知词汇操作")
                }
            }
            require(CustomVocabulary.valid(((terms - before.keys) + after).keys.joinToString("\n"))) { "词表超出容量限制" }
            val plan = JSONObject().put("vocabulary", list).put("before", JSONObject(before)).put("after", JSONObject(after))
            if (operation == "delete" && !AgentExecutionPreferences.allowsDangerousOperations(context))
                return@synchronized ChatToolPolicy.dangerousOperationDenied()
            if (AgentExecutionPreferences.isAutomatic(context)) {
                val scope = AutomaticWriteScope.read(db, run.id)
                val category = if (list == "highlight") "高亮词汇" else "自定义词汇"
                val permitted = when (operation) {
                    "create" -> !args.has("color") && scope.literal(listOf("添加$category", "新增$category"), after.keys.single())
                    "edit" -> !args.has("color") && scope.targets(listOf("修改$category"), listOf(before.keys), after.keys.single())
                    else -> scope.targets(listOf("删除$category"), before.keys.map(::setOf))
                }
                return@synchronized if (permitted) apply(plan) else ChatToolPolicy.unverifiedWriteDenied()
            }
            val label = appText(if (list == "highlight") R.string.highlight_vocabulary else R.string.custom_vocabulary)
            val changes = when (operation) {
                "delete" -> before.keys.map { appText(R.string.approval_delete_vocabulary, label, it) }
                "create" -> listOf(appText(R.string.approval_create_vocabulary, label, display(after.entries.single())))
                else -> listOf(appText(R.string.approval_edit_vocabulary, label, display(before.entries.single()), display(after.entries.single())))
            }
            SessionStore.proposeLocked(context, db, run, call, plan, changes)
        }
    }

    fun apply(plan: JSONObject): ToolResult {
        val list = vocabulary(plan)
        val before = plan.getJSONObject("before").let { row -> row.keys().asSequence().associateWith(row::getString) }
        val after = plan.getJSONObject("after").let { row -> row.keys().asSequence().associateWith(row::getString) }
        if (after.isEmpty() && !AgentExecutionPreferences.allowsDangerousOperations(context))
            return ChatToolPolicy.dangerousOperationDenied()
        val names = before.keys + after.keys
        return synchronized(store(list)) {
            val terms = load(list)
            val current = terms.filterKeys { name -> names.any { sameWord(list, it, name) } }
            val unchanged = current == after
            if (!unchanged) {
                require(current == before) { "词汇已变更，请重新查询并确认" }
                save(list, (terms - before.keys) + after)
            }
            if (after.isEmpty()) result(if (unchanged) "unchanged" else "deleted", list) {
                put("terms", JSONArray(before.keys))
                put("count", before.size)
                if (before.size == 1) put("term", before.keys.single())
            } else result(if (unchanged) "unchanged" else "saved", list) {
                val entry = after.entries.single()
                put("term", term(list, entry.key, entry.value))
            }
        }
    }

    private fun sameWord(list: String, left: String, right: String): Boolean = left.equals(right, ignoreCase = list == "highlight")

    private fun display(term: Map.Entry<String, String>): String = if (term.value.isBlank()) term.key
        else "${term.key} (${appText(HighlightColor.valueOf(term.value).label)})"

    private fun vocabulary(args: JSONObject): String = args.getString("vocabulary").also {
        require(it == "custom" || it == "highlight") { "请选择自定义词汇或高亮词汇" }
    }

    private fun checkedTerm(value: String): String = value.trim().also {
        require(it.isNotEmpty() && it.none(Char::isISOControl) && CustomVocabulary.valid(it)) { "词汇格式无效" }
    }

    private fun store(list: String): Any = if (list == "highlight") HighlightVocabulary else CustomVocabulary

    private fun load(list: String): Map<String, String> = if (list == "highlight") HighlightVocabulary.load(context)
        else CustomVocabulary.words(CustomVocabulary.load(context)).associateWith { "" }

    private fun save(list: String, terms: Map<String, String>) {
        val words = terms.keys.joinToString("\n")
        require(CustomVocabulary.valid(words)) { "词表超出容量限制" }
        check(if (list == "highlight") HighlightVocabulary.save(context, terms) else CustomVocabulary.save(context, words)) {
            "词表保存失败"
        }
    }

    private fun term(list: String, word: String, color: String): JSONObject = JSONObject().put("term", word).apply {
        if (list == "highlight") put("color", color)
    }

    private fun result(status: String, list: String, fields: JSONObject.() -> Unit): ToolResult =
        ToolResult(JSONObject().put("status", status).put("vocabulary", list).apply(fields))
}
