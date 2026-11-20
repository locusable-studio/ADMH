package com.locusable.admh.application.conversation

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.application.agent.StructuredResultTool
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.tools.JsonSchema
import org.json.JSONArray
import org.json.JSONObject

internal object ConversationMemorySkill {
    suspend fun consolidate(
        base: ConversationMemory.Snapshot, batch: ConversationMemory.Batch, config: AiConfig,
        request: suspend (AiConfig, AiProfile, JSONObject) -> String,
    ): String? {
        val input = JSONObject().put("existingMemory", base.text).put("transcript", batch.transcript)
            .put("externalContext", batch.externalContext)
        val entries = if (batch.transcript.isBlank()) emptyList() else runTaskAgent(
            config, modelInput(input), resultTool(batch.externalContext), fixedInput = true, request = request,
            execution = TaskExecution(maxSteps = 1, maxOutputTokens = 2048, commit = { _, _ -> }),
        )
        if (entries.isEmpty()) return null
        return runTaskAgent(config, modelInput(JSONObject().put("existingMemory", base.text)
            .put("newMemories", JSONArray(entries)).put("today", java.time.LocalDate.now().toString())),
            consolidationTool(), fixedInput = true, request = request,
            execution = TaskExecution(maxSteps = 1, maxOutputTokens = 2048, commit = { _, _ -> }))
    }

    private fun modelInput(data: JSONObject) =
        JSONArray().put(JSONObject().put("role", "user").put("content", data.toString()))

    private fun consolidationTool() = StructuredResultTool(
        id = "consolidate_conversation_memory",
        instructions = ConversationSkillPrompts.consolidateConversationMemory(),
        outputSchema = JsonSchema.obj("text" to JsonSchema.string()),
    ) { result ->
        result.getString("text").also {
            require(ConversationMemory.fits(it)) { "长期记忆全文不能超过500字" }
        }
    }

    private fun resultTool(externalContext: Boolean) = StructuredResultTool(
        id = "extract_conversation_memory",
        instructions = ConversationSkillPrompts.conversationMemory(),
        outputSchema = JsonSchema.obj("entries" to JsonSchema.array(JsonSchema.obj(
            "description" to JsonSchema.string(),
            "body" to JsonSchema.string(),
            "type" to JsonSchema.string(),
            "importance" to JSONObject().put("type", "integer"),
            "evidence" to JsonSchema.string(),
            required = listOf("description", "body"),
        )).put("maxItems", 5)),
    ) { result ->
        val entries = result.getJSONArray("entries")
        (0 until entries.length()).mapNotNull { ConversationMemoryCandidate.accept(entries.getJSONObject(it), externalContext) }
    }
}
