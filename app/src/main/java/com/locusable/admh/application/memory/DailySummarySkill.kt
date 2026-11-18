package com.locusable.admh.application.memory

import com.locusable.admh.prompts.AppPrompts

import com.locusable.admh.AppLanguage
import com.locusable.admh.ai.*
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
                        .put("previous_draft",batch.previous ?: JSONObject.NULL).put("sources",JSONArray(batch.rows.map {
                it.json().put("local_started_at",java.time.Instant.ofEpochMilli(it.startedAt).atZone(batch.day.zone).toString())
                    .put("local_ended_at",java.time.Instant.ofEpochMilli(it.endedAt).atZone(batch.day.zone).toString())
            })).toString()))
        val skill = StructuredResultTool("summarize_day", AppPrompts.Skills.dailySummary(AppLanguage.generationInstructions()), schema) { result ->
            result.also { com.locusable.admh.domain.memory.DailySummaryValidation.validate(batch, it) }
        }
        return runTaskAgent(config, input, skill,
            context = mapOf("batch" to JSONObject(input.getJSONObject(0).getString("content"))), execution = execution, request = request)
    }
}
