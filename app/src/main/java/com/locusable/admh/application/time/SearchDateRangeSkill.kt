package com.locusable.admh.application.time

import com.locusable.admh.skill.SkillDefinition

internal object SearchDateRangeSkill {
    const val name = "resolve_search_date_range"

    fun definition(initialTime: String, queryContext: String) = SkillDefinition(name,
        "把检索请求的日期、最近几天或几周、同一轮分页与跨轮追问映射为查询时间范围",
        """
        【时间基准】
        当前用户轮次的发言时间与时区：$initialTime。引用前几轮的相对日期时，使用原发言轮次的时间。
        【检索范围】
        检索时间规则适用于search_memory/search_topics/search_notes/memory_overview/list_changes/recall_conversation：没有明确时间时默认昨天本地00:00至本次提问时刻，不是48小时；只说最近、之前而没有时间单位时仍使用默认范围。独立新问题使用default；同一轮后续检索和分页省略时间参数沿用当前范围。本轮明确说“今天”时使用today，由工具从本地零点计算到提问时刻，优先于继承历史范围。明确指定其他具体日期时使用time_scope=explicit并同时传after/before（毫秒，左闭右开）；仅明确要求全部历史时使用all。追问同一事项且仍沿用此前日期时用inherit继承previous范围；不得因无结果擅自扩大时间，也不得用对话历史中范围外的旧检索结果代替当前范围查询。没有范围内结果要说明该范围内未找到，不能断言全部历史都没有。
        相对时间按本地自然日计算，由工具计算边界，不自行换算毫秒：这几天/最近几天使用recent_days且count=3，今天及前2天；这几周/最近几周使用recent_weeks且count=3，今天及前20天。本周使用this_week，从本周一00:00到提问时刻；上周使用last_week，从上周一00:00到本周一00:00。最近N天/最近N周分别使用recent_days/recent_weeks且count=N，包含今天，共N天/N×7天。以上相对范围不同时传after/before。含糊的“几天/几周”不追问，回复简短注明实际日期范围；用户另有明确范围则服从用户。
        当前检索时间上下文：$queryContext。工具返回的query_range是实际执行范围。按ID读取全文或指定event_position读取旧事件不限制时间；outside_query_range=true的内容仅作补充语境，回答时明确其实际时间，不混作范围内事实。read_memory_context的before/after是条数，不是时间。
        """.trimIndent())
}
