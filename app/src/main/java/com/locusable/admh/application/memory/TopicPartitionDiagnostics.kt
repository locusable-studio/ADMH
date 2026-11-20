package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.ai.ResponseUsage
import java.util.UUID
import org.json.JSONObject

internal class TopicPartitionDiagnostics(
    private val context: Context,
    private val batchId: String,
    private val jobId: Long,
    private val sourceCount: Int,
) {
    private val runId = UUID.randomUUID().toString()
    private var sequence = 0

    fun requestStarted() {
        sequence++
        record("request_started")
    }

    fun requestFinished(response: JSONObject?, failure: Exception? = null) {
        val usage = response?.optJSONObject("usage")
        record("request_finished") {
            put("status", response?.optString("status")?.takeIf { it in setOf("completed", "failed", "incomplete") }
                ?: if (failure == null) "unknown" else "error")
            put("errorType", failure?.javaClass?.simpleName)
            put("totalTokens", usage?.opt("total_tokens") as? Number)
        }
    }

    fun validated() = record("validated")

    fun toolRejected(result: JSONObject) = record("tool_rejected") {
        val schemaError = result.optJSONObject("error")?.has("field") == true
        put("reason", if (schemaError) "invalid_tool_schema" else reason(result.optString("error")))
    }

    fun writeFailed(error: Exception) = record("write_failed") {
        put("reason", reason(error.message))
        put("errorType", error.javaClass.simpleName)
    }

    private fun reason(error: String?): String = when (error) {
        "命令必须为合法 JSON，参数类型必须正确" -> "invalid_tool_json"
        "Too many topics" -> "too_many_topics"
        "Unknown source" -> "unknown_source"
        "Sources must be unique and chronological" -> "source_order_or_duplicate"
        "Empty topic sources" -> "empty_sources"
        "Empty topic title" -> "empty_title"
        "Topic title too long" -> "title_too_long"
        "A topic cannot cross calendar days" -> "cross_day"
        "Invalid previous topic continuation" -> "invalid_continuation"
        "Previous topic changed" -> "previous_topic_changed"
        "Previous topic is no longer latest" -> "previous_topic_not_latest"
        else -> if (error?.endsWith("split the topic at that gap.") == true) "topic_silence" else "other"
    }

    fun committed(groupCount: Int) = record("committed") { put("groupCount", groupCount) }

    private fun record(event: String, fields: JSONObject.() -> Unit = {}) {
        ResponseUsage.recordTopicPartition(context, JSONObject().put("event", event)
            .put("batchId", batchId).put("jobId", jobId).put("runId", runId)
            .put("requestSequence", sequence).put("sourceCount", sourceCount).apply(fields))
    }
}
