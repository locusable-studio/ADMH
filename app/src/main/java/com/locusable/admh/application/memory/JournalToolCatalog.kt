package com.locusable.admh.application.memory

import com.locusable.admh.R
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import org.json.JSONArray
import org.json.JSONObject

internal class JournalToolCatalog(
    definitions: Map<String, ToolDefinition<JSONObject>>, progress: (Int) -> Unit,
) {
    private val active = linkedSetOf("skill", "load_tools", "search_journal", "read_journal", "search_pages",
        "search_sources", "read_source", "resolve_datetime", "resolve_search_date_range")

    private val loader = ToolDefinition(
        JsonSchema.obj("names" to JsonSchema.array(JsonSchema.string()).put("minItems", 1)),
        "按名称一次加载多个工具，下次请求可用。skill 会自动加载对应工具，无需重复加载。\n" +
            directory.entries.joinToString("\n") { (name, summary) -> "$name $summary" },
    ) { args ->
        val names = args.getJSONArray("names")
        val requested = List(names.length(), names::getString)
        for (name in requested) {
            if (name !in active && name in writeTools) {
                val skill = JournalSkills.requiredFor(name)
                throw IllegalArgumentException("先调用 skill 加载 $skill 的规则和工具")
            }
        }
        val loaded = activate(requested)
        progress(R.string.j_load_tools)
        JSONObject().put("available", JSONArray(loaded))
    }

    val tools = definitions + ("load_tools" to loader) + ("skill" to JournalSkills.tool(::activate, progress))

    fun available() = active.toList()

    private fun activate(names: List<String>): List<String> {
        val requested = names.distinct().sorted()
        require(requested.all { it in tools && (it in active || it in directory) }) { "仅可加载目录中的工具，请检查名称。" }
        active.addAll(requested)
        return requested
    }

    companion object {
        val writeTools = setOf("rename_page","add_page_alias","remove_page_alias","delete_page",
            "merge_pages","correct_page_links","reorganize_events","remember_preference","change_vocabulary",
            "undo_changes","link_journal_entities","link_entity_mentions","create_category","update_category",
            "delete_category","reorder_categories","set_entry_categories")

        val directory = mapOf(
            "memory_overview" to "统计日记、原文和最近转写时间",
            "read_daily_summaries" to "读取全天总结",
            "read_source_context" to "读取原文前后文",
            "search_recording_places" to "按录音附近的城市、区县、街道或场所查日记",
            "recall_conversation" to "检索历史对话",
            "semantic_journal" to "语义检索日记",
            "semantic_pages" to "语义检索页面",
            "semantic_sources" to "语义检索原文",
            "extract_journal_entities" to "读取日记的实体提取依据",
            "link_journal_entities" to "为指定日记关联实体",
            "find_entity_mentions" to "按名称找未关联的提及",
            "link_entity_mentions" to "关联已核实的提及",
            "rename_page" to "改实体主名称，原名保留为别名",
            "add_page_alias" to "添加别名",
            "remove_page_alias" to "移除别名",
            "delete_page" to "删除实体，保留日记和原文",
            "merge_pages" to "合并实体",
            "correct_page_links" to "纠正日记关联",
            "reorganize_events" to "归纳、合并或拆分事件",
            "read_long_term_memory" to "读取整理偏好",
            "remember_preference" to "更新整理偏好",
            "search_vocabulary" to "查询纠错词或高亮词",
            "change_vocabulary" to "修改词表",
            "list_changes" to "查询修改历史",
            "undo_changes" to "撤销修改",
        ) + categoryToolDirectory
    }
}
