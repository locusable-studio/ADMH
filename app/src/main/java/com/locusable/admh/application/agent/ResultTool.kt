package com.locusable.admh.application.agent

import com.locusable.admh.tools.*

import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal interface ResultTool<I, O> {
    val id: String
    val skill: com.locusable.admh.skill.SkillDefinition
    val supportingSkills: List<com.locusable.admh.skill.SkillDefinition> get() = emptyList()
    val outputSchema: JSONObject
    suspend fun execute(input: I): O
    fun snapshot(result: O): JSONObject? = null
    fun restore(snapshot: JSONObject): O = error("此工具不支持恢复准备结果")
}

internal suspend fun <I, O> runResultTool(skill: ResultTool<I, O>, input: I): O = try {
    skill.execute(input)
} catch (error: CancellationException) { throw error }
catch (error: ToolValidationException) { throw error }
catch (error: IllegalArgumentException) { throw ToolValidationException(skill.id, "$", error.message ?: "字段校验失败") }
catch (error: org.json.JSONException) { throw ToolValidationException(skill.id, "$", error.message ?: "结构不正确") }
