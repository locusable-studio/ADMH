package com.locusable.admh.application.memory

import com.locusable.admh.tools.ToolDefinition
import org.json.JSONObject

/** Only the two discovery tools are synthetic. Every handler has one explicit access policy. */
internal object JournalToolRegistry {
    private data class Entry(val name: String, val summary: String, val skills: List<String>,
        val proposal: Boolean = false, val skillOnly: Boolean = false)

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
        proposal("create_journal", "新增一条日记", "journal"),
        proposal("update_journal", "修改一条日记的标题、正文或片段", "journal"),
        proposal("delete_journal", "删除一条日记", "journal"),
        read("search_todos", "查待办及完成状态", "todos"),
        read("read_todo", "读取一条待办", "todos"),
        proposal("create_todo", "新增一条待办", "todos"),
        proposal("update_todo", "修改、完成或重新打开一条待办", "todos"),
        proposal("delete_todo", "删除一条待办", "todos"),
        read("search_subtopics", "查子议题，可限定主事件", "subtopics"),
        read("read_subtopic", "读取一个子议题", "subtopics"),
        proposal("create_subtopic", "在主事件下新增一个子议题", "subtopics"),
        proposal("update_subtopic", "修改一个子议题", "subtopics"),
        proposal("delete_subtopic", "删除一个子议题", "subtopics"),
        read("memory_overview", "统计日记、原文和最近转写时间", "review"),
        read("read_daily_summaries", "读取全天总结", "review"),
        read("read_source_context", "读取原文前后文", "timeline", "evidence"),
        Entry("search_recording_places", "按录音附近的城市、区县、街道或场所查日记", listOf("recording_place"), skillOnly=true),
        Entry("search_conversation", "仅查与助手的历史消息或还原追问指代", listOf("chat_history"), skillOnly=true),
        read("semantic_journal", "语义检索日记", "semantic_search"),
        read("semantic_entities", "按相近含义找实体候选，不用于统计或创建日期", "semantic_search"),
        read("semantic_sources", "语义检索原文", "semantic_search"),
        read("extract_journal_entities", "只读指定日记和原文，供核对实体", "entity_linking"),
        proposal("link_journal_entities", "为指定日记关联实体", "entity_linking"),
        read("find_entity_mentions", "按名称找未关联的提及", "link_by_name"),
        proposal("link_entity_mentions", "关联已核实的提及", "link_by_name"),
        read("read_entity", "读取实体名称、完整描述和别名", "entity_correction"),
        proposal("create_entity", "独立新建一个实体", "entity_correction"),
        proposal("update_entity", "修改实体名称或描述，原名保留为别名", "entity_correction"),
        proposal("create_entity_alias", "添加别名", "entity_correction"),
        proposal("update_entity_alias", "修改一个别名", "entity_correction"),
        proposal("delete_entity_alias", "移除别名", "entity_correction"),
        proposal("delete_entity", "删除实体，保留日记和原文", "entity_correction"),
        proposal("merge_entities", "合并实体", "entity_correction"),
        proposal("correct_entity_links", "纠正日记关联", "entity_correction"),
        proposal("reorganize_events", "归纳、合并或拆分事件", "organize_events"),
        read("read_preference", "只读整理偏好，事实查日记或原文", "preferences"),
        proposal("create_preference", "首次设置整理偏好", "preferences"),
        proposal("update_preference", "更新整理偏好", "preferences"),
        proposal("delete_preference", "清空整理偏好", "preferences"),
        read("search_highlight_words", "查询高亮词", "highlight_words"),
        read("read_highlight_word", "读取一个高亮词及其颜色", "highlight_words"),
        proposal("create_highlight_word", "新增一个高亮词", "highlight_words"),
        proposal("update_highlight_word", "修改一个高亮词", "highlight_words"),
        proposal("delete_highlight_word", "移除一个高亮词", "highlight_words"),
        read("search_changes", "查看对话执行的变更及撤销状态，不含自动提取", "change_history"),
        proposal("undo_changes", "撤销修改", "change_history"),
        read("search_categories", "按标签页顺序查询分类、描述、图标、记录数和主体数", "categories", "organize_events"),
        read("read_category", "读取一个分类", "categories"),
        read("search_category_icons", "查看分类图标编号和含义", "categories"),
        proposal("create_category", "新建日记分类", "categories"),
        proposal("update_category", "修改一个分类的名称、描述或图标", "categories"),
        proposal("delete_category", "删除分类，保留日记", "categories"),
        proposal("reorder_categories", "调整分类顺序", "categories"),
        read("search_category_entries", "按分类描述查询主体、最新记录或历史", "categories"),
        read("read_entry_categories", "查看一条日记的分类", "categories"),
        proposal("set_entry_category", "为一条日记添加或移除一个分类", "categories"),
        Entry(JournalTurn.PLAN, "拆解多任务或细分当前项", listOf("task_planning"), skillOnly=true),
    )
    private val entries = core + deferred
    private val registered = entries.associateBy { it.name }
    val initial = listOf("skill","load_tools") + core.map { it.name }
    val batchReads = setOf(
        "search_journal", "search_entities", "search_sources", "read_journal", "read_source",
        "search_todos", "read_todo", "search_subtopics", "read_subtopic", "read_source_context",
        "semantic_journal", "semantic_entities", "semantic_sources", "search_conversation",
    )
    val directory = deferred.associate { it.name to it.summary }
    val bySkill = entries.flatMap { entry -> entry.skills.map { it to entry.name } }
        .groupBy({ it.first }, { it.second })

    init {
        check(registered.size == entries.size)
        check(batchReads.none { registered.getValue(it).proposal })
        check(deferred.all { it.skills.isNotEmpty() && it.summary.isNotBlank() })
    }

    fun isProposal(name: String) = registered[name]?.proposal == true
    fun isLookup(name: String) = registered[name]?.proposal == false &&
        name !in setOf(JournalTurn.PLAN,"resolve_search_date_range","resolve_datetime")
    fun requiredSkill(name: String) = registered[name]?.takeIf { it.proposal || it.skillOnly }?.skills?.single()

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
