package com.locusable.admh.application.agent


import com.locusable.admh.tools.*

import org.json.JSONObject

internal class StructuredResultTool<T : Any>(
    override val id: String,
    instructions: String,
    override val outputSchema: JSONObject,
    private val prepare: suspend (JSONObject) -> T,
) : ResultTool<JSONObject, T> {
    override val skill = com.locusable.admh.skill.SkillDefinition(id, "当前任务的内容与证据规则", instructions)

    override suspend fun execute(input: JSONObject): T {
        JsonSchema.validate(id, outputSchema, input, "result")
        return prepare(input)
    }
}
