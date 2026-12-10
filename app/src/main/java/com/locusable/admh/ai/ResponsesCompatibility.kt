package com.locusable.admh.ai

import com.locusable.admh.agent.AgentTranscript
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal class ResponsesCompatibility(config: AiConfig) {
    private val endpoint = config.endpoint()
    private val provider = AiProvider.from(config)
    val route = MessageDigest.getInstance("SHA-256").digest(
        "$endpoint\n${config.model.trim()}".toByteArray(Charsets.UTF_8),
    ).joinToString("") { "%02x".format(it) }

    fun input(history: JSONArray, omitTool: (JSONObject, String) -> Boolean = { _, _ -> false }): JSONArray =
        AgentTranscript.modelInput(history, omitTool) { event, item, partialResponse ->
            if (!partialResponse && event.optString("responseRoute") == route) nativeItem(item) else portableItem(item)
        }

    private fun nativeItem(item: JSONObject): JSONObject = when {
        item.optString("type") == "function_call" && arguments(item) == null ->
            JSONObject(item.toString()).put("arguments", "{}")
        provider == AiProvider.OPENAI && item.optString("type") == "reasoning" && item.has("status") ->
            JSONObject(item.toString()).apply { remove("status") }
        else -> item
    }

    private fun arguments(item: JSONObject): JSONObject? =
        runCatching { JSONObject(item.optString("arguments")) }.getOrNull()

    private fun portableItem(item: JSONObject): JSONObject? = when (item.optString("type")) {
        "function_call" -> JSONObject().put("type", "function_call")
            .put("call_id", item.getString("call_id")).put("name", item.getString("name"))
            .put("arguments", arguments(item)?.toString() ?: "{}")
        "message" -> {
            val content = item.optJSONArray("content")
            val text = buildString {
                if (content == null) append(item.optString("content"))
                else for (index in 0 until content.length()) {
                    val part = content.optJSONObject(index) ?: continue
                    if (part.optString("type") in setOf("output_text", "input_text")) append(part.optString("text"))
                }
            }
            text.takeIf(String::isNotBlank)?.let {
                JSONObject().put("role", item.optString("role", "assistant")).put("content", it)
            }
        }
        // Provider-owned IDs, signatures, and encrypted reasoning cannot be replayed on a different route.
        else -> null
    }
}
