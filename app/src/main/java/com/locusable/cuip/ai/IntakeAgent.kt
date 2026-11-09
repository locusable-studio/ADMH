package com.locusable.cuip.ai

import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CancellationException

/** The model selects tools; only validated drafts can leave this runtime. */
internal class IntakeAgent(
    private val next: suspend (JSONArray) -> String,
    private val search: suspend (String) -> List<CardMemory>,
    private val extract: suspend (String, CardMemory?) -> JSONObject,
    private val review: suspend (String, List<JSONObject>, List<CardMemory>) -> IntakeVerdict,
    private val repair: suspend (String, String, CardMemory?) -> JSONObject = { text, _, memory -> extract(text, memory) },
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
        if (IntakeReview.needsReminderDate(source)) {
            return IntakeReview.unresolved(source, emptyList(), IntakeVerdict("clarify", "time"))
        }
        repeat(24) {
            val raw = next(history)
            history.put(JSONObject().put("role", "assistant").put("content", raw))
            val result = try {
                val command = JSONObject(raw)
                when (command.getString("tool")) {
                    "search" -> {
                        require(++searches <= 3) { "检索次数已用完，请继续录入" }
                        val query = command.getString("query").trim()
                        require(query.isNotEmpty() && query.length <= 300)
                        val key = query.replace(Regex("""\s+"""), " ").lowercase(java.util.Locale.ROOT)
                        val candidates = searchCache[key] ?: search(query).take(5).map { candidate ->
                            memories.getOrPut(candidate.id) { candidate }
                        }.also { searchCache[key] = it }
                        JSONObject().put("candidates", JSONArray(candidates.map(CardMemory::toJson)))
                    }
                    "stage" -> {
                        require(drafts.size < 12) { "最多拆分12项" }
                        val text = command.getString("text")
                        require(text.isNotBlank() && source.startsWith(text, offset)) { "text 必须是尚未处理原文开头的连续片段，不得遗漏、改写或重复" }
                        if (MemoryReference.requiresLookup(text)) {
                            require(searchCache.isNotEmpty()) { "这段原文明确引用历史卡片，请先检索" }
                            if (!source.contains('\n') && memories.isEmpty()) {
                                return IntakeReview.unresolved(source, drafts, IntakeVerdict("clarify", "reference"))
                            }
                        }
                        val cardId = command.optString("memoryId")
                        val quote = command.optString("reference").trim()
                        val memory = if (cardId.isBlank()) null else {
                            require(quote.isNotBlank() && quote.length <= 100 && text.contains(quote) &&
                                MemoryReference.isReference(quote)) { "引用卡片时需要提供该事项中指向旧记录的原话" }
                            requireNotNull(memories[cardId]) { "只能引用已检索到的卡片" }
                        }
                        val draft = feedback?.let { repair(text, it, memory) } ?: extract(text, memory)
                        if (memory != null) draft.put("memoryReference", JSONObject().put("id", memory.id)
                            .put("quote", quote).put("revision", memory.revision))
                        draft.put("text", text).put("sourceStart", offset).put("sourceEnd", offset + text.length)
                        IntakeReview.validate(source.substring(0, offset + text.length), drafts + draft, memories)
                        drafts.add(draft)
                        offset += text.length
                        JSONObject().put("draft", draft).put("remaining", source.substring(offset))
                    }
                    "finish" -> {
                        require(drafts.isNotEmpty() && source.substring(offset).isBlank()) { "还有原文未录入，请继续 stage" }
                        IntakeReview.validate(source, drafts, memories)
                        val unresolvedReference = !source.contains('\n') && drafts.any {
                            MemoryReference.requiresLookup(it.getString("text")) && !it.has("memoryReference")
                        }
                        val fingerprint = IntakeReview.fingerprint(drafts) + memories.keys.joinToString()
                        if (unresolvedReference && (fingerprint in reviewed || reviewCount >= 3)) {
                            return IntakeReview.unresolved(source, drafts, IntakeVerdict("clarify", "reference"))
                        }
                        if (fingerprint in reviewed || reviewCount >= 3) return IntakeReview.unresolved(source, drafts,
                            IntakeVerdict("continue", "other"), "自动修复未能通过验收，原文和草稿已保留，需要人工确认")
                        reviewCount++
                        val decision = if (drafts.any { draft ->
                                IntakeReview.requiredCategory(draft.getString("text"))?.let {
                                    it != draft.optString("category")
                                } == true
                            }) {
                            IntakeVerdict("continue", "category")
                        } else review(source, drafts, memories.values.toList())
                        val verdict = if (unresolvedReference && decision.completion == "complete")
                            IntakeVerdict("continue", "reference") else decision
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
                                    .put("action", "草稿未保存，已重置；依据验收反馈从原文开头重新 stage，修复后再次 finish")
                                    .put("remaining", source)
                                drafts.clear()
                                offset = 0
                                result
                            }
                            else -> error("未知验收状态")
                        }
                    }
                    else -> error("未知工具，只支持 search、stage、finish")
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
