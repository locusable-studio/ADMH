package com.locusable.admh.application.memory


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
import com.locusable.admh.domain.memory.hasMinimumTopicEvidence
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
        } catch (error: Exception) {
            if (!error.canReduceMemoryBatch()) throw error
            batch = when {
                batch.memories.size > 1 -> batch.copy(
                    memories = batch.memories.take(batch.memories.size / 2),
                    endsAtSilence = false, canDeferTail = false, overflow = null,
                )
                batch.recentTopics.isNotEmpty() && error !is com.locusable.admh.agent.AgentRequestLimitException -> batch.copy(
                    recentTopics = emptyList(), interveningContext = emptyList(), interveningComplete = false,
                )
                else -> throw error
            }
        }
    }
}

internal object TopicPartitionSkill {
    suspend fun partition(batch: TopicBatch, config: AiConfig,
        execution: TaskExecution<TopicPartition> = TaskExecution(),
        collectionPreferences: String = "",
        request: suspend (AiConfig, AiProfile, JSONObject) -> String = ResponsesClient::request): TopicPartition {
        val labels = batch.memories.indices.map { (it + 1).toString() }
        val candidates = batch.recentTopics.mapIndexed { index, candidate -> "p${index + 1}" to candidate }.toMap()
        val sourceSchema = JsonSchema.string(*labels.toTypedArray())
        val schema = JsonSchema.obj("pending_from" to JsonSchema.string("", *labels.toTypedArray()),
            "topics" to JsonSchema.array(JsonSchema.obj(
                "sources" to JsonSchema.array(sourceSchema),
                "title" to JsonSchema.string(),
                "continuation" to JsonSchema.string("", *candidates.keys.toTypedArray()))))
        val originals = labels.zip(batch.memories).toMap()
        val recent = JSONArray(candidates.map { (label, candidate) ->
            val topic = candidate.topic
            JSONObject().put("id", label).put("title", topic.displayTitle)
                .put("started_at", topic.startedAt).put("ended_at", topic.endedAt)
                .put("representative_sources", JSONArray(candidate.evidence.map { it.json(full = false) }))
        })
        val input = JSONArray().put(JSONObject().put("role","user").put("content",JSONObject()
            .put("intervening_sources", JSONArray(batch.interveningContext.map { it.json() }))
            .put("intervening_complete", batch.interveningComplete)
            .put("can_defer_tail", !batch.endsAtSilence && (batch.canDeferTail || batch.overflow != null))
            .put("ends_at_confirmed_silence", batch.endsAtSilence)
            .put("recent_topics", recent).put("new_sources",JSONArray(batch.memories.mapIndexed { i, row -> row.json().put("id", labels[i]) })).toString()))
        val skill = StructuredResultTool("partition_topics", MemorySkillPrompts.topicPartition(), schema) { json ->
            val topics=json.getJSONArray("topics")
            val drafts=(0 until topics.length()).mapNotNull { i ->
                val t=topics.getJSONObject(i)
                val ids=t.getJSONArray("sources")
                val rows = (0 until ids.length()).map { originals.getValue(ids.getString(it)) }
                require(rows.isNotEmpty()) { "Empty topic sources" }
                val continuation = t.getString("continuation").takeIf { it.isNotEmpty() }?.let { candidates.getValue(it).topic.id }
                if (continuation == null && !rows.distinctBy { it.id }.hasMinimumTopicEvidence()) return@mapNotNull null
                TopicDraft(rows.map { it.id }, continuation, t.getString("title").trim().also { require(it.isNotBlank()) { "Empty topic title" } })
            }
            validateTopicDrafts(batch, drafts)
            val pendingFrom = json.getString("pending_from").takeIf { it.isNotEmpty() }?.let { originals.getValue(it).id }
            batch.deferredTailStart(drafts, pendingFrom)
            TopicPartition(drafts, pendingFrom)
        }
        return runTaskAgent(config, input, skill, execution = execution.copy(maxRequests = MEMORY_REQUESTS_PER_BATCH),
            fixedInput = true, trailingInput = MemorySkillPrompts.collectionPreferenceInput(collectionPreferences), request = request)
    }
}
