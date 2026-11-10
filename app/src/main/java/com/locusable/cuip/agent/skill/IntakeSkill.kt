package com.locusable.cuip.agent.skill

import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal interface IntakeSkill<I, O> {
    val id: String
    val instructions: String
    val outputSchema: JSONObject
    suspend fun execute(input: I): O
}

internal suspend fun <I, O> runIntakeSkill(skill: IntakeSkill<I, O>, input: I): O = try {
    skill.execute(input)
} catch (error: CancellationException) { throw error }
catch (error: SkillFailure) { throw error }
catch (error: IllegalArgumentException) { throw SkillFailure(skill.id, "$", error.message ?: "字段校验失败") }
catch (error: org.json.JSONException) { throw SkillFailure(skill.id, "$", error.message ?: "结构不正确") }
