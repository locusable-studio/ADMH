package com.locusable.admh.application.agent

import com.locusable.admh.tools.ToolCall
import org.json.JSONArray
import org.json.JSONObject

private val rangeKeys = listOf("time_scope", "count", "date", "end_date")
private val pinnedTools = setOf("skill", "plan_tasks")

private fun canonical(value: Any?): String = when (value) {
    is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") {
        JSONObject.quote(it) + ":" + canonical(value.get(it))
    }
    is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.get(it)) }
    is String -> JSONObject.quote(value)
    else -> value.toString()
}

internal class TaskReceipts {
    private data class Receipt(val call: ToolCall, val key: String, val output: JSONObject)
    private val receipts = linkedMapOf<String, Receipt>()
    private val compacted = linkedMapOf<String, JSONObject>()

    suspend fun read(call: ToolCall, scope: String, execute: suspend () -> JSONObject): JSONObject {
        val key = call.name + ":" + (if (call.name == "skill") "" else scope) + canonical(call.arguments)
        // Explicit ranges update the conversation scope even when the same query was seen before.
        val previous = if (rangeKeys.any(call.arguments::has)) null else receipts.values.lastOrNull { it.key == key }
        if (previous != null && previous.call.id !in compacted) {
            return JSONObject().put("status", "already_loaded").put("previous_call_id", previous.call.id)
                .put("instruction", "沿用前次结果，继续下一步或提交回答。")
        }
        val output = previous?.output ?: execute()
        if (!output.has("error")) receipts[call.id] = Receipt(call, key, output)
        return output
    }

    fun retain(turn: JSONArray) {
        for (i in 0 until turn.length()) {
            val id = turn.getJSONObject(i).optString("call_id")
            val receipt = receipts[id] ?: continue
            val keep = receipt.call.name in pinnedTools
            val text = receipt.output.toString()
            val limit = if (keep) text.length else 1200
            compacted[id] = JSONObject().put("call_id", id).put("tool", receipt.call.name)
                .put("data", text.take(limit)).put("truncated", text.length > limit)
                .put("query_range", receipt.output.optJSONObject("query_range"))
                .put("next_offset", receipt.output.opt("next_offset"))
                .put("has_more", receipt.output.opt("has_more"))
        }
    }

    fun appendTo(input: JSONArray) {
        if (compacted.isEmpty()) return
        val retained = compacted.values.partition { it.optString("tool") in pinnedTools }
        val evidence = retained.first + retained.second.takeLast(5)
        input.put(JSONObject().put("role","user").put("content",
            JSONObject().put("earlier_tool_results", JSONArray(evidence)).toString()))
    }
}
