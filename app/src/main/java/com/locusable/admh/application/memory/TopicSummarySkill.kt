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
import com.locusable.admh.domain.memory.hasMinimumTopicEvidence
import com.locusable.admh.domain.memory.topicSummarySource
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.application.agent.StructuredResultTool
import org.json.JSONArray
import org.json.JSONObject

internal fun parseTopicReview(batch: ClosedTopicBatch, json: JSONObject): TopicReview {
    val action = json.getString("action")
    if (batch.last) {
        require(action == "keep" || action == "dissolve") { "Final topic review must keep or dissolve" }
        val evidence = json.getString("evidence").trim()
        require(evidence.isNotEmpty() && (batch.rows.any { evidence in it.text } ||
            batch.previous?.summary?.contains(evidence) == true)) {
            "Final topic review evidence must quote the supplied transcript or previous summary"
        }
        if (batch.previous == null && !batch.rows.hasMinimumTopicEvidence()) return TopicReview.Dissolve
    } else require(action == "draft") { "Only the final topic batch can be finalized" }
    return if (action == "dissolve") TopicReview.Dissolve
    else TopicText(json.getString("title").trim(), json.getString("summary").trim()).also { it.validate() }
}

internal object TopicSummarySkill {
    suspend fun summarize(batch: ClosedTopicBatch, config: AiConfig,
        execution: TaskExecution<TopicReview> = TaskExecution(),
        request: suspend (AiConfig,AiProfile,JSONObject) -> String = ResponsesClient::request): TopicReview {
        require(batch.topic.closed)
        val action = if (batch.last) JsonSchema.string("keep", "dissolve") else JsonSchema.string("draft")
        val schema = JsonSchema.obj("action" to action, "title" to JsonSchema.string(),
            "summary" to JsonSchema.string(), "evidence" to JsonSchema.string())
        val input = JSONArray().put(JSONObject().put("role","user").put("content",JSONObject()
            .put("previous_summary",batch.previous?.let { JSONObject().put("title",it.title).put("summary",it.summary) } ?: JSONObject.NULL)
            .put("sources",JSONArray(batch.rows.map { it.topicSummarySource(batch.topic.startedAt) }))
            .put("last_batch", batch.last).toString()))
        val skill = StructuredResultTool("summarize_topic", MemorySkillPrompts.topicSummary(), schema) { json ->
            parseTopicReview(batch, json)
        }
        return runTaskAgent(config, input, skill, execution = execution.copy(maxRequests = MEMORY_REQUESTS_PER_BATCH), fixedInput = true, request = request)
    }
}
