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
import com.locusable.admh.domain.memory.TopicEvidence
import com.locusable.admh.domain.memory.isSingleCharacterMemory
import com.locusable.admh.domain.text.hasTranscriptContent
import com.locusable.admh.domain.memory.topicSummarySource
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.application.agent.StructuredResultTool
import org.json.JSONArray
import org.json.JSONObject

internal fun parseTopicReview(batch: ClosedTopicBatch, json: JSONObject): TopicReview {
    val action = json.getString("action")
    require(if (batch.last) action == "keep" || action == "dissolve" else action == "draft") {
        "Use draft before the final batch and keep or dissolve on the final batch"
    }
    val progress = json.getJSONArray("progress")
    require(progress.length() in 0..3)
    if (action == "dissolve") {
        require(progress.length() == 0) { "Dissolved topics do not have progression evidence" }
        return TopicReview.Dissolve
    }
    require(action != "keep" || progress.length() == 3) {
        "A kept topic needs three excerpts showing the goal, response or action, and a follow-up or result"
    }
    var previousIndex = -1
    var previousEnd = 0
    val seen = mutableSetOf<String>()
    val anchored = List(progress.length()) { index ->
        val entry = progress.getJSONObject(index)
        val label = entry.getString("source")
        val quote = entry.getString("quote").trim()
        val position = (label.drop(1).toIntOrNull() ?: 0) - 1
        require(quote.length <= 160 && hasTranscriptContent(quote) && !isSingleCharacterMemory(quote) && seen.add(quote)) {
            "Progress excerpts must be distinct verbatim transcript text"
        }
        val earlier = label.startsWith('p')
        require(earlier || label.startsWith('s')) { "Unknown progression source" }
        val sourceIndex = if (earlier) position else batch.priorProgress.size + position
        val anchor = if (earlier) {
            val prior = requireNotNull(batch.priorProgress.getOrNull(position)) { "Unknown progression source" }
            require(sourceIndex > previousIndex && prior.quote == quote) { "Use the exact earlier excerpt in order" }
            previousEnd = 0
            prior
        } else {
            val row = requireNotNull(batch.rows.getOrNull(position)) { "Unknown progression source" }
            require(sourceIndex >= previousIndex) { "Progress excerpts must follow transcript order" }
            val offset = row.text.indexOf(quote, if (sourceIndex == previousIndex) previousEnd else 0)
            require(offset >= 0) { "Progress excerpts must be verbatim and non-overlapping" }
            previousEnd = offset + quote.length
            TopicEvidence(row.id, quote)
        }
        previousIndex = sourceIndex
        anchor
    }
    val text = TopicText(json.getString("title").trim(), json.getString("summary").trim()).also { it.validate() }
    return if (action == "draft") TopicReview.Draft(text,
        if (anchored.size >= batch.priorProgress.size) anchored else batch.priorProgress) else text
}

internal object TopicSummarySkill {
    suspend fun summarize(batch: ClosedTopicBatch, config: AiConfig,
        execution: TaskExecution<TopicReview> = TaskExecution(),
        collectionPreferences: String = "",
        request: suspend (AiConfig,AiProfile,JSONObject) -> String = ResponsesClient::request): TopicReview {
        require(batch.topic.closed)
        val action = if (batch.last) JsonSchema.string("keep", "dissolve") else JsonSchema.string("draft")
        val references = batch.priorProgress.indices.map { "p${it + 1}" } + batch.rows.indices.map { "s${it + 1}" }
        val schema = JsonSchema.obj("action" to action, "title" to JsonSchema.string(),
            "summary" to JsonSchema.string(), "progress" to JsonSchema.array(JsonSchema.obj(
                "source" to JsonSchema.string(*references.toTypedArray()), "quote" to JsonSchema.string())))
        val input = JSONArray().put(JSONObject().put("role","user").put("content",JSONObject()
            .put("previous_summary",batch.previous?.let { JSONObject().put("title",it.title).put("summary",it.summary) } ?: JSONObject.NULL)
            .put("previous_progress", JSONArray(batch.priorProgress.mapIndexed { index, anchor ->
                JSONObject().put("source", "p${index + 1}").put("quote", anchor.quote)
            }))
            .put("sources",JSONArray(batch.rows.mapIndexed { index, row -> row.topicSummarySource(batch.topic.startedAt, "s${index + 1}") }))
            .put("last_batch", batch.last).toString()))
        val skill = StructuredResultTool("summarize_topic", MemorySkillPrompts.topicSummary(), schema) { json ->
            parseTopicReview(batch, json)
        }
        val preferenceInput = if (batch.topic.summary.isBlank()) MemorySkillPrompts.collectionPreferenceInput(collectionPreferences) else null
        return runTaskAgent(config, input, skill, execution = execution.copy(maxRequests = MEMORY_REQUESTS_PER_BATCH),
            fixedInput = true, trailingInput = preferenceInput, request = request)
    }
}
