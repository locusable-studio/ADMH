package com.locusable.admh.application.agent

import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolSpec
import org.json.JSONObject

internal fun taskSupportTools(committing: Boolean, fixedInput: Boolean, sections: Set<String>): List<ToolSpec> = buildList {
    if (!committing) {
        add(ToolSpec("finish", JsonSchema.obj(), "确认已校验的提案并结束任务。"))
        add(SkillTool.spec())
    }
    if (!fixedInput) {
        val offset = JSONObject().put("type", "integer").put("minimum", 0)
        if (sections.isNotEmpty()) {
            val contextLimit = JSONObject().put("type", "integer").put("minimum", 1000).put("maximum", 8000)
            add(ToolSpec("read_context", JsonSchema.obj("section" to JsonSchema.string(*sections.sorted().toTypedArray()),
                "offset" to offset, "limit" to contextLimit, required = listOf("section")), "按名称分页读取任务上下文。"))
        }
        add(ToolSpec("read_session", JsonSchema.obj("event" to offset, "offset" to offset,
            "limit" to JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 12000),
            required = listOf("event")), "按日志位置分页读取会话原文。"))
    }
}
