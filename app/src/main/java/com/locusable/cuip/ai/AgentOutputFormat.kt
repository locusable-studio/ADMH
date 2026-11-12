package com.locusable.cuip.ai

import com.locusable.cuip.agent.skill.CardMutationSkill
import com.locusable.cuip.agent.skill.ClassifyAndExtractSkill
import com.locusable.cuip.agent.skill.ResolveIntentSkill
import com.locusable.cuip.agent.skill.SkillSchema
import org.json.JSONObject

internal object AgentOutputFormat {
    private val commandSchema: JSONObject get() {
        val draft = JSONObject(ClassifyAndExtractSkill.outputSchema.toString())
        draft.put("anyOf", draft.remove("oneOf"))
        val entry = SkillSchema.obj(
            "text" to SkillSchema.string(), "intent" to ResolveIntentSkill.outputSchema,
            "operation" to SkillSchema.string("create", "update", "complete", "archive"),
            "memoryId" to SkillSchema.string(), "reference" to SkillSchema.string(),
            "draft" to draft, "patch" to CardMutationSkill.outputSchema,
            required = listOf("text", "intent", "operation"))
        return SkillSchema.obj(
            "tool" to SkillSchema.string("submit", "search", "read", "show_cards", "clarify", "cancel", "acknowledge", "complete"),
            "entries" to SkillSchema.array(entry), "query" to SkillSchema.string(), "id" to SkillSchema.string(),
            "ids" to SkillSchema.array(SkillSchema.string()),
            "issue" to SkillSchema.string(*com.locusable.cuip.agent.IntakeReview.issues.keys.filter { it != "none" }.toTypedArray()),
            "question" to SkillSchema.string(), required = listOf("tool"))
    }

    fun command(config: AiConfig, request: JSONObject): JSONObject =
        apply(config, request, "card_command", commandSchema)

    fun apply(config: AiConfig, request: JSONObject, name: String, schema: JSONObject): JSONObject {
        if (!config.supportsThinking) return request
        return request.put("text", JSONObject().put("format", JSONObject()
            .put("type", "json_schema").put("strict", false).put("name", name).put("schema", schema)))
    }
}
