package com.locusable.admh.application.conversation

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.session.AgentRun
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.session.ToolResult
import com.locusable.admh.data.settings.CustomVocabulary
import com.locusable.admh.data.settings.FullAccessPreferences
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
            if (operation == "delete") return@synchronized delete(db, run, call, list, terms)
            require(!args.has("terms")) { "只有删除词汇时可提供批量词条" }
            val requested = checkedTerm(args.getString("term"))
            val existing = terms.keys.firstOrNull { it.equals(requested, ignoreCase = list == "highlight") }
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
                    save(list, terms + (requested to value))
                    result("saved", list) { put("term", term(list, requested, value)) }
                }
                "edit" -> {
                    val previous = requireNotNull(existing) { "词汇不存在，请先查询词表" }
                    require(args.has("new_term") || color != null) { "请提供新词或颜色" }
                    val next = if (args.has("new_term")) checkedTerm(args.getString("new_term")) else previous
                    require(terms.keys.none { it != previous && it.equals(next, ignoreCase = list == "highlight") }) { "新词已存在" }
                    val value = color ?: terms.getValue(previous)
                    if (previous == next && terms[previous] == value) {
                        return@synchronized result("unchanged", list) { put("term", term(list, next, value)) }
                    }
                    save(list, terms.entries.associate { if (it.key == previous) next to value else it.toPair() })
                    result("saved", list) { put("term", term(list, next, value)) }
                }
                else -> error("未知词汇操作")
            }
        }
    }

    private fun delete(db: SQLiteDatabase, run: AgentRun, call: ToolCall, list: String, terms: Map<String, String>): ToolResult {
        val args = call.arguments
        require(!args.has("color") && !args.has("new_term")) { "删除只需指定词表和目标词汇" }
        require(args.has("term") != args.has("terms")) { "请提供单个词条或一组词条" }
        val requested = if (args.has("terms")) {
            val values = args.getJSONArray("terms")
            require(values.length() in 1..500) { "一次可删除 1 到 500 个词条" }
            List(values.length(), values::getString)
        } else listOf(args.getString("term"))
        val targets = requested.map { word ->
            val checked = checkedTerm(word)
            requireNotNull(terms.keys.firstOrNull { it.equals(checked, ignoreCase = list == "highlight") }) {
                "词汇不存在，请重新查询词表：$checked"
            }
        }.distinct()
        val plan = JSONObject().put("vocabulary", list)
            .put("terms", JSONArray(targets.map { term(list, it, terms.getValue(it)) }))
        if (FullAccessPreferences.enabled(context)) return deleteApproved(plan)
        val label = appText(if (list == "highlight") R.string.highlight_vocabulary else R.string.custom_vocabulary)
        return SessionStore.proposeLocked(context, db, run, call, plan,
            targets.map { appText(R.string.approval_delete_vocabulary, label, it) })
    }

    fun deleteApproved(plan: JSONObject): ToolResult {
        val list = vocabulary(plan)
        val targets = plan.optJSONArray("terms")?.let { values -> List(values.length(), values::getJSONObject) }
            ?: listOf(plan)
        return synchronized(store(list)) {
            val terms = load(list)
            val names = targets.map { it.getString("term") }
            val alreadyRemoved = names.none(terms::containsKey)
            if (!alreadyRemoved) {
                require(targets.all { terms[it.getString("term")] == it.optString("color") }) {
                    "词汇已变更，请重新查询并确认删除"
                }
                save(list, terms - names.toSet())
            }
            result(if (alreadyRemoved) "unchanged" else "deleted", list) {
                put("terms", JSONArray(names))
                put("count", names.size)
                if (names.size == 1) put("term", names.single())
            }
        }
    }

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
