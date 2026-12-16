package com.locusable.admh.application.memory

import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import org.json.JSONObject

internal object JournalSkills {
    private data class Skill(val description: String, val instructions: String)

    private val skills = mapOf(
        "timeline" to Skill("跨日追问、相对时间和改期", """
            先确定用户指的是发言时间还是事件时间。日记和原文按记录时间筛选，计划中的日期可能只在正文里。
            追问“那天”时从 history 或 recall_conversation 找到原问题，用 resolve_datetime 的 message_id 和 days 还原当时的日期，再按 date 查询。原话中的相对时间则传 source_id。
            跨午夜按来源时间计算。多个版本按明确更正串联，区分提议和已确认安排。没有钟点时只给日期。
        """),
        "evidence" to Skill("人物归属、原话和上下文核对", """
            从 search_journal 或 read_journal 的 source_ids 找原文，或用 search_sources 找关键词。指代不清时用 read_source_context 看同次录音的前后文，截断处用 read_source 核实。
            本人发言可用 self_only 筛选。未命中可能是未录入声纹或没有匹配，不能据此否定本人说过。被提及者、说话人和行动者分别判断，不能把相邻片段当作同一人说的。
            引用只摘原文中的必要部分，注明日期时间。推断和直接引语分开。
        """),
        "review" to Skill("多日回顾、项目进展和页面汇总", """
            跨日回顾先按范围读 read_daily_summaries，再用 search_journal 补缺少总结的日期和最新进展。没有总结不等于没有记录。
            指定页面时先 search_pages 定位，再以 page_id 查日记。父子记录、重复转写和全天总结按事件去重，按日期整理进展、决定和仍未确定的事项。
            有 has_more 时按需翻页，未查全不要声称完整或据此计算总数。用户只要求原文、日记或总结时只查该来源。
        """)
    )

    fun tool(progress: (String) -> Unit) = ToolDefinition(
        JsonSchema.obj("name" to JsonSchema.string(*skills.keys.toTypedArray())),
        skills.entries.joinToString("；", prefix = "按需加载专项规则。") { (name, skill) -> "$name：${skill.description}" }
    ) { args ->
        val name = args.getString("name")
        val skill = requireNotNull(skills[name])
        progress(appText(R.string.j_skill))
        JSONObject().put("name", name).put("content", skill.instructions.trimIndent())
    }
}
