package com.locusable.admh.application.memory


import com.locusable.admh.domain.memory.MEMORY_REQUESTS_PER_BATCH
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.domain.memory.ClosedTopicBatch
import com.locusable.admh.domain.memory.TopicReview
import com.locusable.admh.domain.memory.TopicText
import com.locusable.admh.domain.memory.topicSummarySource
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.application.agent.StructuredResultTool
import org.json.JSONArray
import org.json.JSONObject

internal object TopicSummarySkill {
    suspend fun summarize(batch: ClosedTopicBatch, config: AiConfig,
        execution: TaskExecution<TopicReview> = TaskExecution(),
        request: suspend (AiConfig,AiProfile,JSONObject) -> String = ResponsesClient::request): TopicReview {
        require(batch.topic.closed)
        val action = if (batch.last) JsonSchema.string("keep", "dissolve") else JsonSchema.string("draft")
        val schema = JsonSchema.obj("action" to action, "title" to JsonSchema.string(),"summary" to JsonSchema.string())
        val input = JSONArray().put(JSONObject().put("role","user").put("content",JSONObject()
            .put("previous_summary",batch.previous?.let { JSONObject().put("title",it.title).put("summary",it.summary) } ?: JSONObject.NULL)
            .put("sources",JSONArray(batch.rows.map { it.topicSummarySource(batch.topic.startedAt) }))
            .put("last_batch", batch.last).toString()))
        val skill = StructuredResultTool("summarize_topic", MemorySkillPrompts.topicSummary(), schema) { json ->
            if (json.getString("action") == "dissolve") {
                require(batch.last)
                TopicReview.Dissolve
            } else TopicText(json.getString("title").trim(),json.getString("summary").trim()).also { it.validate() }
        }
        return runTaskAgent(config, input, skill, execution = execution.copy(maxRequests = MEMORY_REQUESTS_PER_BATCH), fixedInput = true, request = request)
    }
}
