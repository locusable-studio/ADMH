package com.locusable.admh.application.memory


import com.locusable.admh.agent.ModelCallException
import com.locusable.admh.domain.memory.MEMORY_REQUESTS_PER_BATCH
import com.locusable.admh.ai.*
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.domain.memory.TopicBatch
import com.locusable.admh.domain.memory.TopicPartition
import com.locusable.admh.domain.memory.deferredTailStart
import com.locusable.admh.domain.memory.TopicDraft
import com.locusable.admh.domain.memory.validateTopicDrafts
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.application.agent.StructuredResultTool
import org.json.JSONArray
import org.json.JSONObject

internal suspend fun <T> partitionWithContextFallback(
    original: TopicBatch,
    partition: suspend (TopicBatch) -> T,
): T {
    var batch = original
    while (true) {
        try {
            return partition(batch)
        } catch (error: ModelCallException) {
            if (error !is RequestContextLimitException &&
                (error !is AiHttpException || error.code != "context_length_exceeded")) throw error
            batch = when {
                batch.memories.size > 1 -> batch.copy(
                    memories = batch.memories.take(batch.memories.size / 2),
                    endsAtSilence = false, canDeferTail = false, overflow = null,
                )
                batch.previous != null -> batch.copy(
                    previous = null, context = emptyList(), interveningContext = emptyList(),
                    interveningComplete = false,
                )
                else -> throw error
            }
        }
    }
}

internal object TopicPartitionSkill {
    suspend fun partition(batch: TopicBatch, config: AiConfig,
        execution: TaskExecution<TopicPartition> = TaskExecution(),
        request: suspend (AiConfig, AiProfile, JSONObject) -> String = ResponsesClient::request): TopicPartition {
        val evidence = JsonSchema.obj("id" to JsonSchema.string(), "quote" to JsonSchema.string())
        val schema = JsonSchema.obj("pending_from" to JsonSchema.string(), "topics" to JsonSchema.array(JsonSchema.obj(
            "sources" to JsonSchema.array(JsonSchema.string()),
            "opening" to evidence, "response" to evidence,
            "activity_boundary" to evidence,
            "title" to JsonSchema.string(),
            "continues_previous" to JSONObject().put("type", "boolean"))))
        val previous = batch.previous?.let { JSONObject()
            .put("title",it.displayTitle).put("started_at",it.startedAt).put("ended_at",it.endedAt).put("representative_sources",JSONArray(batch.context.map { row -> row.json() })) }
        val input = JSONArray().put(JSONObject().put("role","user").put("content",JSONObject()
            .put("intervening_sources", JSONArray(batch.interveningContext.map { it.json() }))
            .put("intervening_complete", batch.interveningComplete)
            .put("can_defer_tail", !batch.endsAtSilence && (batch.canDeferTail || batch.overflow != null))
            .put("ends_at_confirmed_silence", batch.endsAtSilence)
            .put("previous_topic",previous ?: JSONObject.NULL).put("new_sources",JSONArray(batch.memories.map { it.json() })).toString()))
        val skill = StructuredResultTool("partition_topics", MemorySkillPrompts.topicPartition(), schema) { json ->
            val topics=json.getJSONArray("topics")
            val drafts=(0 until topics.length()).map { i ->
                val t=topics.getJSONObject(i)
                val ids=t.getJSONArray("sources")
                val sources = (0 until ids.length()).map { ids.getString(it) }
                val continues = t.getBoolean("continues_previous")
                if (i > 0) {
                    val boundary = t.getJSONObject("activity_boundary")
                    val quote = boundary.getString("quote").trim()
                    val before = topics.getJSONObject(i - 1).getJSONArray("sources")
                    val left = batch.memories.indexOfFirst { it.id == before.getString(before.length() - 1) }
                    val right = batch.memories.indexOfFirst { it.id == sources.firstOrNull() }
                    require(left >= 0 && right > left && quote.isNotEmpty() &&
                        batch.memories.subList(left, right + 1).any { it.id == boundary.getString("id") && quote in it.text }) {
                        "Provide verbatim evidence at the boundary that the activity changed, or merge the groups"
                    }
                }
                val opening = t.getJSONObject("opening")
                val response = t.getJSONObject("response")
                val openingId = opening.getString("id")
                val responseId = response.getString("id")
                val openingRows = if (continues) batch.context else batch.memories
                val openingText = openingRows.firstOrNull { it.id == openingId }?.text
                val responseText = batch.memories.firstOrNull { it.id == responseId }?.text
                val firstQuote = opening.getString("quote").trim()
                val nextQuote = response.getString("quote").trim()
                require(continues || openingId in sources) { "Opening must belong to the topic" }
                require(responseId in sources && (continues || sources.indexOf(openingId) <= sources.indexOf(responseId))) {
                    "Response must follow the opening within the topic"
                }
                val start = openingText?.indexOf(firstQuote) ?: -1
                val offset = if (openingId == responseId) start + firstQuote.length else 0
                require(firstQuote.isNotEmpty() && nextQuote.isNotEmpty() && start >= 0 &&
                    responseText != null && responseText.indexOf(nextQuote, offset) >= 0) {
                    "Quote the opening and its subsequent response verbatim from their sources"
                }
                TopicDraft(sources,continues,t.getString("title").trim().also { require(it.isNotBlank()) { "Empty topic title" } })
            }
            validateTopicDrafts(batch, drafts)
            val pendingFrom = json.getString("pending_from").ifEmpty { null }
            batch.deferredTailStart(drafts, pendingFrom)
            TopicPartition(drafts, pendingFrom)
        }
        return runTaskAgent(config, input, skill, execution = execution.copy(maxRequests = MEMORY_REQUESTS_PER_BATCH), fixedInput = true, request = request)
    }
}
