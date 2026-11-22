package com.locusable.admh.application.memory


import com.locusable.admh.domain.memory.MEMORY_REQUESTS_PER_BATCH
import com.locusable.admh.AppLanguage
import com.locusable.admh.ai.*
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.domain.memory.TopicBatch
import com.locusable.admh.domain.memory.TopicDraft
import com.locusable.admh.domain.memory.validateTopicDrafts
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.application.agent.StructuredResultTool
import org.json.JSONArray
import org.json.JSONObject

internal object TopicPartitionSkill {
    suspend fun partition(batch: TopicBatch, config: AiConfig,
        execution: TaskExecution<List<TopicDraft>> = TaskExecution(),
        request: suspend (AiConfig, AiProfile, JSONObject) -> String = ResponsesClient::request): List<TopicDraft> {
        val schema = JsonSchema.obj("topics" to JsonSchema.array(JsonSchema.obj(
            "sources" to JsonSchema.array(JsonSchema.string()),
            "title" to JsonSchema.string(),
            "continues_previous" to JSONObject().put("type", "boolean"))))
        val previous = batch.previous?.let { JSONObject()
            .put("title",it.displayTitle).put("started_at",it.startedAt).put("ended_at",it.endedAt).put("representative_sources",JSONArray(batch.context.map { row -> row.json() })) }
        val input = JSONArray().put(JSONObject().put("role","user").put("content",JSONObject()
            .put("intervening_sources", JSONArray(batch.interveningContext.map { it.json() }))
            .put("intervening_complete", batch.interveningComplete)
            .put("ends_at_confirmed_silence", batch.endsAtSilence)
            .put("previous_topic",previous ?: JSONObject.NULL).put("new_sources",JSONArray(batch.memories.map { it.json() })).toString()))
        val skill = StructuredResultTool("partition_topics", MemorySkillPrompts.topicPartition(AppLanguage.generationInstructions()), schema) { json ->
            val topics=json.getJSONArray("topics")
            val drafts=(0 until topics.length()).map { i ->
                val t=topics.getJSONObject(i)
                val ids=t.getJSONArray("sources")
                TopicDraft((0 until ids.length()).map { ids.getString(it) },t.getBoolean("continues_previous"),t.getString("title").trim().also { require(it.isNotBlank()) { "Empty topic title" } })
            }
            validateTopicDrafts(batch,drafts)
            drafts
        }
        return runTaskAgent(config, input, skill, execution = execution.copy(maxRequests = MEMORY_REQUESTS_PER_BATCH), fixedInput = true, request = request)
    }
}
