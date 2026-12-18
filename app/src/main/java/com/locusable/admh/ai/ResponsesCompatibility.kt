package com.locusable.admh.ai

import org.json.JSONArray
import org.json.JSONObject

private val stablePrefixModels = Regex("""gpt-[56](?:[.-].+)?""", RegexOption.IGNORE_CASE)

internal fun AiConfig.reasoningInclude(): JSONArray? =
    if (provider == AiProvider.CUSTOM) null else JSONArray().put("reasoning.encrypted_content")

internal class ResponsesCompatibility(config: AiConfig) {
    private val provider = AiProvider.fromBaseUrl(config.baseUrl)
    private val custom = config.provider == AiProvider.CUSTOM
    private val nativeReplay = !custom || config.credentialScope.isNotBlank()
    val officialOpenAI = provider == AiProvider.OPENAI && config.provider == AiProvider.OPENAI
    val supportsStablePrefix = officialOpenAI && stablePrefixModels.matches(config.model.trim())

    fun replay(items: JSONArray): JSONArray = JSONArray().apply {
        for (i in 0 until items.length()) {
            val item=items.getJSONObject(i)
            val projected=if(nativeReplay) nativeItem(item) else portableItem(item)
            if(projected!=null) put(projected)
        }
    }

    private fun nativeItem(item: JSONObject): JSONObject? = when {
        custom && item.optString("type") == "reasoning" && (item.opt("encrypted_content") as? String).isNullOrBlank() -> null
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
