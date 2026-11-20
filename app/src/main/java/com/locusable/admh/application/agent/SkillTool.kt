package com.locusable.admh.application.agent

import com.locusable.admh.skill.SkillRegistry
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolSpec
import org.json.JSONObject

internal object SkillTool {
    fun spec() = ToolSpec("skill", JsonSchema.obj("name" to JsonSchema.string()), "按名称加载可用技能的完整规则。")

    fun load(registry: SkillRegistry, arguments: JSONObject): JSONObject =
        registry.load(arguments.getString("name"))
}
