package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.R
import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.JournalPage
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import org.json.JSONArray
import org.json.JSONObject

internal fun journalTools(context: Context, time: ConversationTime,
    read: MutableMap<String,JournalBlock>, details: MutableMap<String,JournalBlock>,
    pages: MutableMap<String,JournalPage>, changes: JournalChangeTools, turn: JournalTurn,
    onPlan: () -> Unit = {}, authorizePlace: suspend (JSONObject) -> Boolean = { false },
    progress: (String) -> Unit) = JournalToolRegistry.assemble(
        processingTools(context,time,progress),
        conversationTools(context,time,read,details,progress),
        journalSearchTools(context,time,read,pages,{ turn.question },{ turn.clarification },authorizePlace,progress),
        changes.tools(time,read,details),
        mapOf(JournalTurn.PLAN to turn.planner(changes::prepared) {
            changes.discardPlans()
            onPlan()
        }),
    )

internal class JournalToolCatalog(
    definitions: Map<String, ToolDefinition<JSONObject>>, progress: (Int) -> Unit,
) {
    init { JournalToolRegistry.validate(definitions.keys) }

    private val active = JournalToolRegistry.initial.toCollection(linkedSetOf())

    private val loader = ToolDefinition(
        JsonSchema.obj("names" to JsonSchema.array(JsonSchema.string()).put("minItems", 1)),
        "按名称一次加载缺少的只读工具，下一步可用。修改需先加载对应 skill。\n" +
            directory.filterKeys { JournalToolRegistry.requiredSkill(it) == null }.entries
                .joinToString("\n") { (name, summary) -> "$name $summary" },
    ) { args ->
        val names = args.getJSONArray("names")
        val requested = List(names.length(), names::getString)
        for (name in requested) {
            val skill = JournalToolRegistry.requiredSkill(name)
            if (name !in active && skill != null) {
                throw IllegalArgumentException("先调用 skill 加载 $skill 的规则和工具")
            }
        }
        val loaded = activate(requested)
        progress(R.string.j_load_tools)
        JSONObject().put("available", JSONArray(loaded))
    }

    val tools = definitions.mapValues { (name,tool) ->
        val fallback = alternatives[name] ?: return@mapValues tool
        tool.after { args,output ->
            if (args.optString("query").isNotBlank() && !args.has("position") && args.optInt("offset") == 0 &&
                args.optString("date_basis","journal") == "journal" && !output.has("error") &&
                (output.optInt("total",-1) == 0 || output.optJSONArray("sources")?.length() == 0)) {
                activate(listOf(fallback))
                val filters = JSONObject(args.toString())
                for (key in listOf("order","offset","date_basis")) filters.remove(key)
                output.put("retry",JSONObject().put("tool",fallback).put("arguments",filters)
                    .put("instruction","只说明当前短语未命中。回忆内容可换短词或用此工具查同一范围的候选，再核实。精确统计、序号和逐字查找不能用候选替代。"))
            }
        }
    } + ("load_tools" to loader) + ("skill" to JournalSkills.tool(::activate, progress))

    fun available() = active.toList()

    private fun activate(names: List<String>): List<String> {
        val requested = names.distinct().sorted()
        require(requested.all { it in tools && (it in active || it in directory) }) { "仅可加载目录中的工具，请检查名称。" }
        active.addAll(requested)
        return requested
    }

    companion object {
        private val alternatives = mapOf("search_journal" to "semantic_journal",
            "search_entities" to "semantic_entities", "search_sources" to "semantic_sources")
        val directory get() = JournalToolRegistry.directory
    }
}
