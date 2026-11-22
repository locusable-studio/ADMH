package com.locusable.admh.application.memory


import com.locusable.admh.domain.memory.MEMORY_REQUESTS_PER_BATCH
import com.locusable.admh.AppLanguage
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.domain.memory.ClosedTopicBatch
import com.locusable.admh.domain.memory.TopicText
import com.locusable.admh.domain.memory.topicSummarySource
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.application.agent.StructuredResultTool
import org.json.JSONArray
import org.json.JSONObject

internal object TopicSummarySkill {
    suspend fun summarize(batch: ClosedTopicBatch, config: AiConfig,
        execution: TaskExecution<TopicText> = TaskExecution(),
        request: suspend (AiConfig,AiProfile,JSONObject) -> String = ResponsesClient::request): TopicText {
        require(batch.topic.closed)
        val schema = JsonSchema.obj("title" to JsonSchema.string(),"summary" to JsonSchema.string())
        val input = JSONArray().put(JSONObject().put("role","user").put("content",JSONObject()
            .put("previous_summary",batch.previous?.let { JSONObject().put("title",it.title).put("summary",it.summary) } ?: JSONObject.NULL)
            .put("sources",JSONArray(batch.rows.map { it.topicSummarySource(batch.topic.startedAt) })).toString()))
        val skill = StructuredResultTool("summarize_topic", MemorySkillPrompts.topicSummary(AppLanguage.generationInstructions(), batch.last), schema) { json ->
            TopicText(json.getString("title").trim(),json.getString("summary").trim()).also { it.validate() }
        }
        return runTaskAgent(config, input, skill, execution = execution.copy(maxRequests = MEMORY_REQUESTS_PER_BATCH), fixedInput = true, request = request)
    }
}
