package com.locusable.admh.application.memory

import com.locusable.admh.skill.SkillDefinition

import com.locusable.admh.tools.canonicalJson

import com.locusable.admh.application.intake.IntakeMemoryExtractionTool
import com.locusable.admh.application.intake.ExtractionInput
import com.locusable.admh.domain.card.NoteText
import com.locusable.admh.domain.text.hasTranscriptContent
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
        "从环境对话中提取有来源的记忆并合并相关事实", MemorySkillPrompts.memoryExtraction(java.time.ZoneId.systemDefault().id))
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
            "subject_quote" to JsonSchema.string(), "fact_quote" to JsonSchema.string(),
            "retrieval" to JsonSchema.obj("subject" to JsonSchema.string(), "question" to JsonSchema.string(),
                "answer_quote" to JsonSchema.string()),
            "target_id" to JsonSchema.string(), "structured" to draftSchema,
            required = listOf("title", "content", "sources", "subject_quote", "fact_quote", "retrieval"))))

    override suspend fun execute(input: JSONObject): List<JSONObject> {
        JsonSchema.validate(id, outputSchema, input, "result")
        val cards = input.getJSONArray("cards")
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
            val selectedTexts = selected.map { it.getString("text") }
            val subjectQuote = card.getString("subject_quote").trim()
            val factQuote = card.getString("fact_quote").trim()
            require(subjectQuote.length <= 160 && hasTranscriptContent(subjectQuote) &&
                (selectedTexts + previous?.optString("text").orEmpty() + previous?.optString("title").orEmpty()).any { subjectQuote in it }) {
                "事项对象必须逐字引用已选原文或正在更新的卡片"
            }
            require(factQuote.length <= 160 && hasTranscriptContent(factQuote) && selectedTexts.any { factQuote in it }) {
                "关键信息必须逐字引用已选的本批原文"
            }
            val evidence = listOfNotNull(previous?.optString("text"), selectedTexts.joinToString("\n")).joinToString("\n")
            val title = card.getString("title").trim()
            val content = card.getString("content").trim()
            require(title.length in 1..200 && content.length <= 30_000)
            NoteText.validate(title, evidence)
            NoteText.validate(content, evidence)
            val retrieval = card.getJSONObject("retrieval")
            val subject = retrieval.getString("subject").trim()
            val question = retrieval.getString("question").trim()
            val answer = retrieval.getString("answer_quote").trim()
            require(listOf(subject, question, answer).all { it.length <= 160 && hasTranscriptContent(it) }) {
                "必须提供具体的查找对象、问题和正文答案摘录"
            }
            require((subject in title || subject in content) && subject in question && subject != question) {
                "查找问题必须明确写出标题或正文中的同一具体对象"
            }
            require(answer in content && answer != subject) { "正文必须包含可回答查找问题的摘录，不能只重复对象" }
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
                .put("title", title).put("memorySources", sources)
        }
    }
}
