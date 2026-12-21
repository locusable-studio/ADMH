package com.locusable.admh.application.memory

import com.locusable.admh.tools.ToolDefinition
import org.json.JSONObject

/** Only the two discovery tools are synthetic. Every handler has one explicit access policy. */
internal object JournalToolRegistry {
    private data class Entry(val name: String, val summary: String, val skills: List<String>,
        val proposal: Boolean = false, val gatedRead: Boolean = false)

    private fun read(name: String, summary: String, vararg skills: String) =
        Entry(name,summary,skills.toList())

    private fun proposal(name: String, summary: String, skill: String) =
        Entry(name,summary,listOf(skill),proposal=true)

    private val core = listOf(
        read("search_journal", ""), read("read_journal", ""), read("search_entities", ""),
        read("search_sources", ""), read("read_source", ""),
        read("resolve_datetime", "", "timeline"), read("resolve_search_date_range", "", "timeline"),
    )
    private val deferred = listOf(
        read("memory_overview", "统计日记、原文和最近转写时间", "review"),
        read("read_daily_summaries", "读取全天总结", "review"),
        read("read_source_context", "读取原文前后文", "timeline", "evidence"),
        Entry("search_recording_places", "按录音附近的城市、区县、街道或场所查日记", listOf("recording_place"), gatedRead=true),
        Entry("recall_conversation", "仅查与助手的历史消息或还原追问指代", listOf("chat_history"), gatedRead=true),
        read("semantic_journal", "语义检索日记", "semantic_search"),
        read("semantic_entities", "按相近含义找实体候选，不用于统计或创建日期", "semantic_search"),
        read("semantic_sources", "语义检索原文", "semantic_search"),
        read("extract_journal_entities", "只读指定日记和原文，供核对实体", "entity_linking"),
        proposal("link_journal_entities", "为指定日记关联实体", "entity_linking"),
        read("find_entity_mentions", "按名称找未关联的提及", "link_by_name"),
        proposal("link_entity_mentions", "关联已核实的提及", "link_by_name"),
        proposal("rename_entity", "改实体主名称，原名保留为别名", "entity_correction"),
        proposal("add_entity_alias", "添加别名", "entity_correction"),
        proposal("remove_entity_alias", "移除别名", "entity_correction"),
        proposal("delete_entity", "删除实体，保留日记和原文", "entity_correction"),
        proposal("merge_entities", "合并实体", "entity_correction"),
        proposal("correct_entity_links", "纠正日记关联", "entity_correction"),
        proposal("reorganize_events", "归纳、合并或拆分事件", "organize_events"),
        read("read_long_term_memory", "只读整理偏好，事实查日记或原文", "preferences"),
        proposal("remember_preference", "更新整理偏好", "preferences"),
        read("search_vocabulary", "查询纠错词或高亮词", "vocabulary"),
        proposal("change_vocabulary", "修改词表", "vocabulary"),
        read("list_changes", "查看对话执行的变更及撤销状态，不含自动提取", "change_history"),
        proposal("undo_changes", "撤销修改", "change_history"),
        read("list_categories", "按标签页顺序查看分类、描述、图标、记录数和主体数", "categories", "organize_events"),
        read("list_category_icons", "查看分类图标编号和含义", "categories"),
        proposal("create_category", "新建日记分类", "categories"),
        proposal("update_category", "修改分类名称、描述或图标", "categories"),
        proposal("delete_category", "删除分类，保留日记", "categories"),
        proposal("reorder_categories", "调整分类顺序", "categories"),
        read("list_category_entries", "按分类描述查询主体、最新记录或历史", "categories"),
        read("get_entry_categories", "查看一条日记的分类", "categories"),
        proposal("set_entry_categories", "增减一条日记的分类", "categories"),
    )
    private val entries = core + deferred
    private val registered = entries.associateBy { it.name }
    val initial = listOf("skill","load_tools") + core.map { it.name }
    val directory = deferred.associate { it.name to it.summary }
    val bySkill = entries.flatMap { entry -> entry.skills.map { it to entry.name } }
        .groupBy({ it.first }, { it.second })

    init {
        check(registered.size == entries.size)
        check(deferred.all { it.skills.isNotEmpty() && it.summary.isNotBlank() })
    }

    fun isProposal(name: String) = registered[name]?.proposal == true
    fun requiredSkill(name: String) = registered[name]?.takeIf { it.proposal || it.gatedRead }?.skills?.single()

    fun validate(names: Set<String>) {
        check(registered.keys == names) {
            "Missing journal tools: ${registered.keys - names}, unregistered: ${names - registered.keys}"
        }
    }

    fun assemble(vararg modules: Map<String,ToolDefinition<JSONObject>>) = buildMap {
        for (module in modules) for ((name,handler) in module) {
            check(put(name,handler) == null) { "Duplicate journal tool: $name" }
        }
    }
}
