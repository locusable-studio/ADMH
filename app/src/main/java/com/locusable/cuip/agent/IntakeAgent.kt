package com.locusable.cuip.agent

import com.locusable.cuip.agent.skill.CardMutationSkill
import com.locusable.cuip.agent.skill.ClassifyAndExtractSkill
import com.locusable.cuip.agent.skill.CompletionInput
import com.locusable.cuip.agent.skill.ExtractionInput
import com.locusable.cuip.agent.skill.IntakeSkillRegistry
import com.locusable.cuip.agent.skill.MutationInput
import com.locusable.cuip.agent.skill.ResolveIntentSkill
import com.locusable.cuip.agent.skill.ReviewCompletionSkill
import com.locusable.cuip.agent.skill.SkillFailure
import com.locusable.cuip.agent.skill.runIntakeSkill
import com.locusable.cuip.domain.memory.CardMemory
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** The model selects tools; only validated drafts can leave this runtime. */
internal class IntakeAgent(
    private val next: suspend (JSONArray) -> String,
    private val execute: (suspend (List<JSONObject>) -> AgentToolResult)? = null,
    private val complete: (suspend (List<JSONObject>) -> Unit)? = null,
    private val checkpoint: suspend (JSONArray) -> Unit = {},
    private val search: suspend (String) -> List<CardMemory>,
    private val read: suspend (String) -> CardMemory = { error("当前环境不支持读取卡片") },
    private val extract: suspend (String, CardMemory?) -> JSONObject = { _, _ -> error("请使用 submit 并提供完整草稿") },
    private val review: suspend (String, List<JSONObject>, List<CardMemory>) -> IntakeVerdict,
    private val repair: suspend (String, String, CardMemory?) -> JSONObject = { text, _, memory -> extract(text, memory) },
    private val prepare: suspend (String, JSONObject, CardMemory?) -> JSONObject = { _, draft, _ -> draft },
) {
    suspend fun run(source: String, messages: JSONArray? = null, authorized: List<JSONObject>? = null): List<JSONObject> {
        val history = messages?.let { JSONArray(it.toString()) }
            ?: JSONArray().put(JSONObject().put("role", "user").put("content", source))
        val drafts = mutableListOf<JSONObject>()
        var offset = 0
        var searches = 0
        val memories = linkedMapOf<String, CardMemory>()
        var feedback: String? = null
        var reviewCount = 0
        var executed: List<JSONObject>? = null
        var committed = false
        suspend fun stage(command: JSONObject): JSONObject {
            require(drafts.size < 12) { "最多拆分12项" }
            val entry = PlannedEntry.decode(command, source)
            val text = entry.sourceText
            require(text.isNotBlank() && source.startsWith(text, offset)) { "text 必须是尚未处理原文开头的连续片段，不得遗漏、改写或重复" }
            val cardId = entry.memoryId
            val quote = entry.reference
            val memory = if (cardId.isBlank()) null else {
                require(quote.isNotBlank() && quote.length <= 100 && text.contains(quote)) { "引用卡片时需要提供该事项中指向旧记录的原话" }
                requireNotNull(memories[cardId]) { "只能引用已检索到的卡片" }
            }
            val intent = entry.intent
            val operation = entry.operation

            val draft = if (operation == CardOperation.CREATE) entry.draft?.let {
                runIntakeSkill(ClassifyAndExtractSkill, ExtractionInput(text, it, memory, prepare))
            } ?: feedback?.let { repair(text, it, memory) } ?: extract(text, memory)
            else runIntakeSkill(CardMutationSkill, MutationInput(text, operation.value, entry.patch, memory))
            intent?.let { draft.put("intent", it.toJson()) }
            ResolveIntentSkill.validateDraft(draft)
            if (IntakeSkillRegistry.directNote(draft)) require(draft.optString("noteText").isNotBlank()) { "明确保存笔记时提供data.contentParts，仅引用需保存内容，去掉保存指令" }
            if (memory != null) draft.put("memoryReference", JSONObject().put("id", memory.id)
                .put("quote", quote).put("revision", memory.revision))
            draft.put("text", text).put("sourceStart", offset).put("sourceEnd", offset + text.length)
            IntakeReview.validate(source.substring(0, offset + text.length), drafts + draft, memories)
            drafts.add(draft)
            offset += text.length
            return JSONObject().put("draft", draft).put("remaining", source.substring(offset))
        }
        if (authorized != null) {
            val outcome = checkNotNull(execute).invoke(authorized)
            executed = authorized
            committed = outcome.committed
            history.put(AgentTranscript.toolResult(java.util.UUID.randomUUID().toString(), "authorized_submit", outcome.output))
            checkpoint(history)
            if (outcome.concluded) return authorized
        }
        repeat(24) {
            val raw = next(history)
            val callId = java.util.UUID.randomUUID().toString()
            history.put(JSONObject().put("role", "assistant").put("callId", callId).put("content", raw))
            checkpoint(history)
            val result = try {
                var command = JSONObject(raw)
                if (command.getString("tool") == "submit") {
                    check(!committed) { "本轮整批写入已完成，不能重复写入；请依据工具结果完成回复或继续检索" }
                    val entries = command.getJSONArray("entries")
                    ClassifyAndExtractSkill.validateBatch(source, entries)
                    drafts.clear()
                    offset = 0
                    try {
                        for (index in 0 until entries.length()) try {
                            stage(entries.getJSONObject(index))
                        } catch (error: SkillFailure) {
                            val field = if (error.field == "$") "entries[$index]" else "entries[$index].${error.field}"
                            throw SkillFailure(error.skill, field, error.message ?: "事项校验失败")
                        }
                        require(source.substring(offset).isBlank()) { "提交遗漏了原文，请完整重新提交" }
                    } catch (error: Exception) {
                        drafts.clear()
                        offset = 0
                        throw error
                    }
                    command = JSONObject().put("tool", "finish")
                }
                when (command.getString("tool")) {
                    "complete" -> {
                        val completed = checkNotNull(executed) { "尚无执行结果，不能宣称完成；请先调用工具或澄清" }
                        complete?.invoke(completed)
                        history.put(AgentTranscript.toolResult(callId, "complete", JSONObject().put("status", "completed")))
                        checkpoint(history)
                        return completed
                    }
                    "cancel" -> return listOf(JSONObject().put("text", source).put("cancelIntake", true))
                    "acknowledge" -> return listOf(JSONObject().put("text", source).put("acknowledge", true))
                    "show_cards" -> {
                        val ids = command.getJSONArray("ids")
                        require(ids.length() in 0..5) { "最多展示5张卡片" }
                        require(searches > 0) { "查询必须先检索卡片" }
                        val selected = (0 until ids.length()).map { ids.getString(it) }
                        require(selected.distinct().size == selected.size)
                        val references = selected.map { id ->
                            val memory = requireNotNull(memories[id]) { "只能展示本轮检索到的卡片" }
                            JSONObject().put("id", id).put("revision", memory.revision)
                        }
                        val queryDrafts = listOf(JSONObject().put("text", source).put("queryCards", JSONArray(references)))
                        if (execute == null) return queryDrafts
                        val outcome = execute.invoke(queryDrafts)
                        executed = queryDrafts
                        outcome.output
                    }
                    "clarify" -> {
                        val verdict = ReviewCompletionSkill.clarification(JSONObject().put("question", command.opt("question"))
                            .put("issue", command.opt("issue")))
                        return IntakeReview.unresolved(source, drafts, verdict)
                    }
                    "read" -> {
                        val id = command.getString("id")
                        require(memories.containsKey(id)) { "只能读取已检索到的卡片" }
                        val card = read(id)
                        require(card.id == id && !card.textTruncated) { "读取卡片内容不完整" }
                        memories[id] = card
                        JSONObject().put("card", card.toJson())
                    }
                    "search" -> {
                        require(++searches <= 3) { "检索次数已用完，请继续录入" }
                        val query = command.getString("query").trim()
                        require(query.length <= 300)
                        val candidates = search(query).take(5).onEach { memories[it.id] = it }
                        JSONObject().put("candidates", JSONArray(candidates.map(CardMemory::toJson)))
                    }
                    "stage" -> {
                        check(!committed) { "本轮写入已完成，不能重复写入" }
                        stage(command)
                    }
                    "finish" -> {
                        check(!committed) { "本轮写入已完成，使用complete结束" }
                        require(drafts.isNotEmpty() && source.substring(offset).isBlank()) { "还有原文未录入，请继续 stage" }
                        IntakeReview.validate(source, drafts, memories)
                        if (reviewCount >= 3) return IntakeReview.unresolved(source, drafts,
                            IntakeVerdict("continue", "other"), "自动整理未完成，原文已保留，请稍后重试")
                        reviewCount++
                        val verdict = runIntakeSkill(ReviewCompletionSkill, CompletionInput(source, drafts, memories.values.toList(), review))
                        when (verdict.completion) {
                            "complete" -> {
                                val approved = drafts.map { it.put("intakeReview", verdict.toJson()) }
                                if (execute == null) return approved
                                val outcome = execute.invoke(approved)
                                executed = approved
                                committed = outcome.committed
                                if (outcome.concluded) {
                                    history.put(AgentTranscript.toolResult(callId, "submit", outcome.output))
                                    checkpoint(history)
                                    return approved
                                }
                                outcome.output
                            }
                            "clarify" -> {
                                history.put(JSONObject().put("role", "assistant").put("content", verdict.question))
                                checkpoint(history)
                                return IntakeReview.unresolved(source, drafts, verdict)
                            }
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
                    else -> error("未知工具，只支持当前任务声明的工具")
                }
            } catch (error: CancellationException) { throw error }
            catch (error: ModelCallException) { throw error }
            catch (error: java.io.IOException) { throw error }
            catch (error: SkillFailure) { JSONObject().put("error", error.toJson()) }
            catch (error: IllegalArgumentException) { JSONObject().put("error", error.message) }
            catch (error: IllegalStateException) { JSONObject().put("error", error.message) }
            catch (error: org.json.JSONException) { JSONObject().put("error", "命令必须为合法 JSON，参数类型必须正确") }
            val tool = runCatching { JSONObject(raw).optString("tool", "invalid") }.getOrDefault("invalid")
            history.put(AgentTranscript.toolResult(callId, tool, result))
            checkpoint(history)
        }
        error("录入处理超出步骤限制，原文已保留")
    }
}
