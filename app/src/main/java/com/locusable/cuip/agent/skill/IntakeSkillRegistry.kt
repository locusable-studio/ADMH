package com.locusable.cuip.agent.skill

import org.json.JSONObject

internal object IntakeSkillRegistry {
    val registered: List<IntakeSkill<*, *>> = listOf(ResolveIntentSkill, ClassifyAndExtractSkill, CardMutationSkill)
    val instructions: String get() = registered.joinToString("\n") { skill ->
        "skill=" + skill.id + "\n" + skill.instructions
    }
    fun directNote(draft: JSONObject): Boolean = draft.optJSONObject("intent")?.let {
        it.optString("mode") == "new" && it.optString("category") == "note" &&
            draft.optString("operation", "create") == "create" && draft.optString("category") == "note"
    } == true
}
