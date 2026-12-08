package com.locusable.admh.application.memory


import com.locusable.admh.domain.memory.MEMORY_REQUESTS_PER_BATCH
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.domain.memory.DailyMemoryBatch
import com.locusable.admh.application.agent.StructuredResultTool
import org.json.JSONArray
import org.json.JSONObject

internal object DailySummarySkill {
    private val schema get() = com.locusable.admh.domain.memory.DailySummaryValidation.schema

    suspend fun summarize(batch: DailyMemoryBatch, config: AiConfig,
        execution: TaskExecution<JSONObject> = TaskExecution(),
        request: suspend (AiConfig,AiProfile,JSONObject) -> String = ResponsesClient::request): JSONObject {
        val input=JSONArray().put(JSONObject().put("role","user").put("content",JSONObject()
            .put("date",batch.day.date.toString()).put("timezone",batch.day.zone.id).put("cutoff",batch.cutoff)
            .put("day_overview", batch.overview)
            .put("previous_draft", batch.previous ?: JSONObject.NULL)
            .put("last_batch", batch.last)
            .put("sources", JSONArray(batch.rows.map { row ->
                JSONObject().put("id", row.id).put("text", row.text)
                    .put("local_started_at", java.time.Instant.ofEpochMilli(row.startedAt).atZone(batch.day.zone).toLocalTime().toString())
                    .apply {
                        if (row.speaker.status == "matched" && (!row.speakerIsSelf || row.hasConfirmedSelfSpeech)) {
                            put("speaker", JSONObject().put("status", "matched")
                                .put("name", row.speakerName).put("is_self", row.hasConfirmedSelfSpeech))
                        }
                        row.audioTags?.let { put("emotion", it.emotion).put("event", it.event) }
                    }
            })).toString()))
        val skill = StructuredResultTool("summarize_day", MemorySkillPrompts.dailySummary(), schema) { result ->
            result.also { com.locusable.admh.domain.memory.DailySummaryValidation.validate(batch, it) }
        }
        return runTaskAgent(config, input, skill,
            fixedInput = true, execution = execution.copy(maxRequests = MEMORY_REQUESTS_PER_BATCH), request = request)
    }
}
