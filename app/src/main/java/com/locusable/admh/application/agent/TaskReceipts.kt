package com.locusable.admh.application.agent

import com.locusable.admh.tools.ToolCall
import org.json.JSONArray
import org.json.JSONObject

private const val RANGE = "resolve_search_date_range"
private val pinnedTools = setOf("skill", "plan_tasks", RANGE)

private fun canonical(value: Any?): String = when (value) {
    is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") {
        JSONObject.quote(it) + ":" + canonical(value.get(it))
    }
    is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.get(it)) }
    is String -> JSONObject.quote(value)
    else -> value.toString()
}

internal class TaskReceipts(private val onCompact: (ToolCall) -> Unit = {}) {
    private data class Receipt(val call: ToolCall, val key: String, val output: JSONObject)
    private val receipts = linkedMapOf<String, Receipt>()
    private val compacted = linkedMapOf<String, JSONObject>()

    fun key(call: ToolCall, scope: String) =
        call.name + ":" + (if (call.name == "skill") "" else scope) + ":" + canonical(call.arguments)

    private fun previous(call: ToolCall, key: String) =
        if (call.name == RANGE) null else receipts.values.lastOrNull { it.key == key }

    private fun reload(call: ToolCall, previous: Receipt?) = previous == null ||
        previous.call.id in compacted && call.name in setOf("read_journal","read_todo","read_subtopic")

    fun needsLoad(call: ToolCall, key: String) = reload(call,previous(call,key))

    suspend fun read(call: ToolCall, scope: String, execute: suspend () -> JSONObject): JSONObject {
        val key = key(call,scope)
        val previous = previous(call,key)
        if (previous != null && previous.call.id !in compacted) {
            return JSONObject().put("status", "already_loaded").put("previous_call_id", previous.call.id)
                .apply {
                    for (field in listOf("total","query_range","has_more","next_offset","retry","candidates_only"))
                        put(field,previous.output.opt(field))
                }
                .put("instruction", when {
                    previous.output.has("retry") -> "相同短语已查空，回忆内容请改用同一范围的短词或 retry，精确查找沿用原结果。"
                    previous.output.optBoolean("has_more") -> "本页已读。需要后续内容请保留筛选条件，按 next_offset 续查。"
                    else -> "沿用前次结果，继续下一步或提交回答。"
                })
        }
        val output = if (reload(call,previous)) execute() else checkNotNull(previous).output
        if (!output.has("error") && !output.has("action_id")) receipts[call.id] = Receipt(call, key, output)
        return output
    }

    private fun summary(output: JSONObject): JSONObject {
        val result = JSONObject()
        for (key in output.keys()) {
            when (val value = output.get(key)) {
                is JSONArray -> {
                    val items = JSONArray()
                    for (i in 0 until value.length()) {
                        val item = value.optJSONObject(i) ?: continue
                        val brief = JSONObject()
                        for (field in item.keys()) {
                            when {
                                field == "title" || field == "name" -> brief.put(field,item.optString(field).take(60))
                                field == "matched_excerpt" -> brief.put(field,item.optString(field).take(120))
                                field == "source_ids" -> item.optJSONArray(field)?.let { ids ->
                                    if (ids.length() in 1..4) brief.put(field,ids)
                                }
                                field == "id" || field.endsWith("_id") || field in setOf("revision","time","matched_field",
                                    "matched_at","kind","done","outside_query_range") -> brief.put(field,item.get(field))
                            }
                        }
                        if (brief.length() == 0) continue
                        if (result.toString().length + items.toString().length + brief.toString().length > 980) break
                        items.put(brief)
                    }
                    if (items.length() > 0) result.put(key,items)
                }
                else -> if (value.toString().length <= 120 && result.toString().length < 960) result.put(key,value)
            }
        }
        return result
    }

    fun retain(turn: JSONArray) {
        for (i in 0 until turn.length()) {
            val id = turn.getJSONObject(i).optString("call_id")
            if (id in compacted) continue
            val receipt = receipts[id] ?: continue
            onCompact(receipt.call)
            val keep = receipt.call.name in pinnedTools
            val truncated = !keep && receipt.output.toString().length > 1200
            compacted[id] = JSONObject().put("call_id", id).put("tool", receipt.call.name)
                .put("arguments",receipt.call.arguments.takeIf { !keep && it.toString().length <= 512 })
                .put("data", if (truncated) summary(receipt.output) else receipt.output).put("truncated", truncated)
                .put("query_range", receipt.output.optJSONObject("query_range"))
                .put("next_offset", receipt.output.opt("next_offset"))
                .put("has_more", receipt.output.opt("has_more"))
        }
    }

    fun appendTo(input: JSONArray) {
        if (compacted.isEmpty()) return
        val retained = compacted.values.partition { it.optString("tool") in pinnedTools }
        val lastRange = retained.first.lastOrNull { it.optString("tool") == RANGE }
        val evidence = retained.first.filter { it.optString("tool") != RANGE || it === lastRange } + retained.second.takeLast(5)
        input.put(JSONObject().put("role","user").put("content",
            JSONObject().put("earlier_tool_results", JSONArray(evidence)).toString()))
    }
}
