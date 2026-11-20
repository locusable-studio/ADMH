package com.locusable.admh.application.memory

import com.locusable.admh.skill.SkillDefinition

import com.locusable.admh.tools.canonicalJson

import com.locusable.admh.application.intake.IntakeMemoryExtractionTool
import com.locusable.admh.application.intake.ExtractionInput
import com.locusable.admh.domain.card.NoteText
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.application.agent.ResultTool
import org.json.JSONArray
import org.json.JSONObject

internal class MemoryExtractionTool(
    private val byId: Map<String, JSONObject>,
    private val existing: Map<String, JSONObject>,
    private val prepare: suspend (String, JSONObject, Long) -> JSONObject,
) : ResultTool<JSONObject, List<JSONObject>> {
    override val skill = SkillDefinition("extract_memories",
        "从环境对话中提取有来源的记忆并合并相关事实", MemorySkillPrompts.memoryExtraction(com.locusable.admh.AppLanguage.generationInstructions(), java.time.ZoneId.systemDefault().id))
    override val id = skill.name
    override val supportingSkills = listOf(com.locusable.admh.application.time.DateTimeSkill.definition)
    override fun snapshot(result: List<JSONObject>): JSONObject = JSONObject()
        .put("version", 1).put("cards", JSONArray(result.map { JSONObject(it.toString()) }))

    override fun restore(snapshot: JSONObject): List<JSONObject> {
        require(snapshot.getInt("version") == 1)
        val cards = snapshot.getJSONArray("cards")
        require(cards.length() <= 30)
        return (0 until cards.length()).map { JSONObject(cards.getJSONObject(it).toString()) }
    }
    private val draftSchema = JSONObject(IntakeMemoryExtractionTool.outputSchema.toString()).apply { put("anyOf", remove("oneOf")) }
    override val outputSchema = JsonSchema.obj("cards" to JsonSchema.array(JsonSchema.obj(
            "title" to JsonSchema.string(), "content" to JsonSchema.string(), "sources" to JsonSchema.array(JsonSchema.string()),
            "target_id" to JsonSchema.string(), "structured" to draftSchema, required = listOf("title", "content", "sources"))))

    override suspend fun execute(input: JSONObject): List<JSONObject> {
        JsonSchema.validate(id, outputSchema, input, "result")
        val json = input

        val cards = json.getJSONArray("cards")
        require(cards.length() <= 30)
        val targets = mutableSetOf<String>()
        return (0 until cards.length()).map { index ->
            val card = cards.getJSONObject(index)
            val target = card.optString("target_id")
            val previous = if (target.isBlank()) null else requireNotNull(existing[target]) { "只能更新提供的已有回忆" }.also {
                require(targets.add(target)) { "同一已有卡片只能更新一次" }
            }
            val sources = card.getJSONArray("sources")
            require(sources.length() in 1..120)
            val selected = (0 until sources.length()).map {
                requireNotNull(byId[sources.getString(it)]) { "来源必须是本批原文 ID" }
            }
            val evidence = listOfNotNull(previous?.optString("text"), selected.joinToString("\n") { it.getString("text") }).joinToString("\n")
            val content = card.getString("content").trim()
            require(card.getString("title").length <= 200 && content.length <= 30_000)
            NoteText.validate(content, evidence)
            val structured = card.optJSONObject("structured")
            val root = if (structured == null || structured.optString("category") == "note") JSONObject().put("category", "note").put("noteText", content)
            else IntakeMemoryExtractionTool.execute(ExtractionInput(evidence, structured, null) { text, draft, _ ->
                prepare(text, draft, selected.first().getLong("started_at"))
            })
            if (previous != null) {
                require(root.getString("category") == previous.optString("category")) { "更新不能改变卡片类型" }
                root.put("_target", target).put("_expected", com.locusable.admh.tools.canonicalJson(previous))
            }
            if (root.optString("category") == "todo") root.put("suggestedReminderAt", root.optLong("reminderAt"))
            root.put("reminderAt", 0).put("reminderState", "none").put("text", content)
                .put("title", card.getString("title")).put("memorySources", sources)
        }
    }
}
