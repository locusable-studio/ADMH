package com.locusable.admh.application.intake

import com.locusable.admh.application.agent.ResultTool
import org.json.JSONObject

internal object IntakeSkills {
    val registered: List<ResultTool<*, *>> = listOf(IntentTool, CardExtractionTool, CardMutationTool)
    fun registry() = com.locusable.admh.skill.SkillRegistry(registered.map { it.skill } + DateTimeSkill.definition)
    fun directNote(draft: JSONObject): Boolean = draft.optJSONObject("intent")?.let {
        it.optString("mode") == "new" && it.optString("category") == "note" &&
            draft.optString("operation", "create") == "create" && draft.optString("category") == "note"
    } == true
}
