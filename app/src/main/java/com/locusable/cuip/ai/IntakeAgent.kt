package com.locusable.cuip.ai

import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CancellationException

/** The model selects tools; only validated drafts can leave this runtime. */
internal class IntakeAgent(
    private val next: suspend (JSONArray) -> String,
    private val search: suspend (String) -> List<CardMemory>,
    private val extract: suspend (String, CardMemory?) -> JSONObject = { _, _ -> error("请使用 submit 并提供完整草稿") },
    private val review: suspend (String, List<JSONObject>, List<CardMemory>) -> IntakeVerdict,
    private val repair: suspend (String, String, CardMemory?) -> JSONObject = { text, _, memory -> extract(text, memory) },
    private val prepare: suspend (String, JSONObject, CardMemory?) -> JSONObject = { _, draft, _ -> draft },
) {
    suspend fun run(source: String): List<JSONObject> {
        val history = JSONArray().put(JSONObject().put("role", "user").put("content", source))
        val drafts = mutableListOf<JSONObject>()
        var offset = 0
        var searches = 0
        val searchCache = mutableMapOf<String, List<CardMemory>>()
        val memories = linkedMapOf<String, CardMemory>()
        var feedback: String? = null
        var reviewCount = 0
        val reviewed = mutableSetOf<String>()
        val failedCommands = mutableMapOf<String, Int>()
        suspend fun stage(command: JSONObject): JSONObject {
            require(drafts.size < 12) { "最多拆分12项" }
            val text = command.getString("text")
            require(text.isNotBlank() && source.startsWith(text, offset)) { "text 必须是尚未处理原文开头的连续片段，不得遗漏、改写或重复" }
            val cardId = command.optString("memoryId")
            val quote = command.optString("reference").trim()
            val memory = if (cardId.isBlank()) null else {
                require(quote.isNotBlank() && quote.length <= 100 && text.contains(quote)) { "引用卡片时需要提供该事项中指向旧记录的原话" }
                requireNotNull(memories[cardId]) { "只能引用已检索到的卡片" }
            }
            val operation = command.optString("operation", "create")
            val draft = if (operation == "create") command.optJSONObject("draft")?.let { prepare(text, it, memory) } ?: feedback?.let { repair(text, it, memory) } ?: extract(text, memory)
            else {
                requireNotNull(memory) { "操作已有卡片必须先检索并指定对象" }
                require(operation in setOf("update", "complete", "archive"))
                JSONObject().put("category", "note").put("operation", operation)
                    .put("patch", command.optJSONObject("patch") ?: JSONObject())
            }
            if (memory != null) draft.put("memoryReference", JSONObject().put("id", memory.id)
                .put("quote", quote).put("revision", memory.revision))
            draft.put("text", text).put("sourceStart", offset).put("sourceEnd", offset + text.length)
            IntakeReview.validate(source.substring(0, offset + text.length), drafts + draft, memories)
            drafts.add(draft)
            offset += text.length
            return JSONObject().put("draft", draft).put("remaining", source.substring(offset))
        }
        repeat(24) {
            val raw = next(history)
            history.put(JSONObject().put("role", "assistant").put("content", raw))
            val result = try {
                var command = JSONObject(raw)
                if (command.getString("tool") == "submit") {
                    val entries = command.getJSONArray("entries")
                    require(entries.length() in 1..12) { "一次提交必须包含1到12项" }
                    drafts.clear()
                    offset = 0
                    try {
                        for (index in 0 until entries.length()) stage(entries.getJSONObject(index))
                        require(source.substring(offset).isBlank()) { "提交遗漏了原文，请完整重新提交" }
                    } catch (error: Exception) {
                        drafts.clear()
                        offset = 0
                        throw error
                    }
                    command = JSONObject().put("tool", "finish")
                }
                when (command.getString("tool")) {
                    "search" -> {
                        require(++searches <= 3) { "检索次数已用完，请继续录入" }
                        val query = command.getString("query").trim()
                        require(query.length <= 300)
                        val key = query.replace(Regex("""\s+"""), " ").lowercase(java.util.Locale.ROOT)
                        val candidates = searchCache[key] ?: search(query).take(5).map { candidate ->
                            memories.getOrPut(candidate.id) { candidate }
                        }.also { searchCache[key] = it }
                        JSONObject().put("candidates", JSONArray(candidates.map(CardMemory::toJson)))
                    }
                    "stage" -> {
                        stage(command)
                    }
                    "finish" -> {
                        require(drafts.isNotEmpty() && source.substring(offset).isBlank()) { "还有原文未录入，请继续 stage" }
                        IntakeReview.validate(source, drafts, memories)
                        val fingerprint = IntakeReview.fingerprint(drafts) + memories.keys.joinToString()
                        if (fingerprint in reviewed || reviewCount >= 3) return IntakeReview.unresolved(source, drafts,
                            IntakeVerdict("continue", "other"), "自动修复未能通过验收，原文和草稿已保留，需要人工确认")
                        reviewCount++
                        val verdict = review(source, drafts, memories.values.toList())
                        reviewed.add(fingerprint)
                        when (verdict.completion) {
                            "complete" -> {
                                if (drafts.any { it.optString("category") == "todo" && it.optString("reminderState") == "needs_time" })
                                    return IntakeReview.unresolved(source, drafts, IntakeVerdict("clarify", "time"))
                                return drafts.map { it.put("intakeReview", verdict.toJson()) }
                            }
                            "clarify" -> return IntakeReview.unresolved(source, drafts, verdict)
                            "continue" -> {
                                feedback = verdict.feedback
                                val result = JSONObject().put("review", verdict.toJson()).put("rejectedDrafts", JSONArray(drafts))
                                    .put("action", "草稿未保存，已重置；依据验收反馈从原文开头重新 submit 完整草稿")
                                    .put("remaining", source)
                                drafts.clear()
                                offset = 0
                                result
                            }
                            else -> error("未知验收状态")
                        }
                    }
                    else -> error("未知工具，只支持 search、submit")
                }
            } catch (error: CancellationException) { throw error }
            catch (error: AiHttpException) { throw error }
            catch (error: java.io.IOException) { throw error }
            catch (error: IllegalArgumentException) { JSONObject().put("error", error.message) }
            catch (error: IllegalStateException) { JSONObject().put("error", error.message) }
            catch (error: org.json.JSONException) { JSONObject().put("error", "命令必须为合法 JSON，参数类型必须正确") }
            if (result.has("error")) {
                val key = "$offset:${raw.trim()}:${result.optString("error")}"
                val attempts = (failedCommands[key] ?: 0) + 1
                failedCommands[key] = attempts
                check(attempts < 3) { "录入连续遇到相同错误，原文已保留" }
            }
            history.put(JSONObject().put("role", "user").put("content", JSONObject().put("tool_result", result).toString()))
        }
        error("录入处理超出步骤限制，原文已保留")
    }
}
