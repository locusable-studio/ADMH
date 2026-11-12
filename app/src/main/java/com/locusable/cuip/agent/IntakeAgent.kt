package com.locusable.cuip.agent

import com.locusable.cuip.agent.skill.CardMutationSkill
import com.locusable.cuip.agent.skill.ClassifyAndExtractSkill
import com.locusable.cuip.agent.skill.ExtractionInput
import com.locusable.cuip.agent.skill.IntakeSkillRegistry
import com.locusable.cuip.agent.skill.MutationInput
import com.locusable.cuip.agent.skill.ResolveIntentSkill
import com.locusable.cuip.agent.skill.ClarificationSkill
import com.locusable.cuip.agent.skill.SkillFailure
import com.locusable.cuip.agent.skill.runIntakeSkill
import com.locusable.cuip.domain.memory.CardMemory
import com.locusable.cuip.domain.conversation.ConversationLimit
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
    private val prepare: suspend (String, JSONObject, CardMemory?) -> JSONObject = { _, draft, _ -> draft },
) {
    suspend fun run(source: String, messages: JSONArray? = null, authorized: List<JSONObject>? = null): List<JSONObject> {
        val history = messages?.let { JSONArray(it.toString()) }
            ?: JSONArray().put(JSONObject().put("role", "user").put("content", source))
        require(ConversationLimit.userTurns(history) <= ConversationLimit.MAX_TURNS) { "会话超过10轮，请开启新会话" }
        val drafts = mutableListOf<JSONObject>()
        var searches = 0
        val memories = linkedMapOf<String, CardMemory>()
        var executed: List<JSONObject>? = null
        var committed = false
        suspend fun stage(command: JSONObject): JSONObject {
            require(drafts.size < 12) { "最多拆分12项" }
            val entry = PlannedEntry.decode(command, source)
            val text = entry.sourceText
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
            } ?: extract(text, memory)
            else runIntakeSkill(CardMutationSkill, MutationInput(text, operation.value, entry.patch, memory))
            intent?.let { draft.put("intent", it.toJson()) }
            ResolveIntentSkill.validateDraft(draft)
            if (IntakeSkillRegistry.directNote(draft)) require(draft.optString("noteText").isNotBlank()) { "明确保存笔记时提供data.contentParts，仅引用需保存内容，去掉保存指令" }
            if (memory != null) draft.put("memoryReference", JSONObject().put("id", memory.id)
                .put("quote", quote).put("revision", memory.revision))
            draft.put("text", text)
            SourceEvidence.attach(draft, command, source)
            IntakeReview.validate(source, drafts + draft, memories)
            drafts.add(draft)
            return JSONObject().put("draft", draft)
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
            val response = runCatching { JSONObject(raw) }.getOrNull()
            if (response != null && !response.has("_callId") && response.optString("tool") in setOf("_response", "_parallel")) {
                val items = response.getJSONArray("_responseItems")
                history.put(JSONObject().put("role", "assistant").put("content", "").put("responseItems", items))
                if (response.getString("tool") == "_response") {
                    val completed = executed
                    if (completed != null) {
                        complete?.invoke(completed)
                        checkpoint(history)
                        return completed
                    }
                    history.put(JSONObject().put("role", "system").put("content",
                        "本轮还没有卡片工具的执行结果，文字不能代替执行或澄清。请继续调用工具；需要补充用clarify，结束无操作的确认用acknowledge，放弃用cancel。"))
                } else {
                    for (index in 0 until items.length()) {
                        val call = items.getJSONObject(index)
                        if (call.optString("type") == "function_call") history.put(AgentTranscript.toolResult(
                            call.getString("call_id"), call.getString("name"), JSONObject().put("error",
                                "这一批工具均未执行。每步调用一个工具并观察结果；多个写入事项合并到一次submit。")))
                    }
                }
                checkpoint(history)
                return@repeat
            }
            val callId = runCatching { JSONObject(raw).optString("_callId") }.getOrNull().orEmpty().ifBlank { java.util.UUID.randomUUID().toString() }
            history.put(JSONObject().put("role", "assistant").put("callId", callId).put("content", raw))
            checkpoint(history)
            val result = try {
                var command = JSONObject(raw)
                require(!command.has("_argumentError")) { command.getString("_argumentError") }
                if (command.getString("tool") == "submit") {
                    check(!committed) { "本轮整批写入已完成，不能重复写入；请依据工具结果完成回复或继续检索" }
                    val entries = command.getJSONArray("entries")
                    ClassifyAndExtractSkill.validateBatch(source, entries)
                    drafts.clear()
                    try {
                        for (index in 0 until entries.length()) try {
                            stage(entries.getJSONObject(index))
                        } catch (error: SkillFailure) {
                            val field = if (error.field == "$") "entries[$index]" else "entries[$index].${error.field}"
                            throw SkillFailure(error.skill, field, error.message ?: "事项校验失败")
                        }
                    } catch (error: Exception) {
                        drafts.clear()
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
                    "cancel", "acknowledge" -> {
                        val tool = command.getString("tool")
                        history.put(AgentTranscript.toolResult(callId, tool, JSONObject().put("status", tool)))
                        checkpoint(history)
                        return listOf(JSONObject().put("text", source).put(if (tool == "cancel") "cancelIntake" else "acknowledge", true))
                    }
                    "show_cards" -> {
                        val ids = command.getJSONArray("ids")
                        require(ids.length() in 0..5) { "最多展示5张卡片" }
                        require(memories.isNotEmpty() || searches > 0) { "查询必须先检索或读取卡片" }
                        val selected = (0 until ids.length()).map { ids.getString(it) }
                        require(selected.distinct().size == selected.size)
                        val references = selected.map { id ->
                            val memory = requireNotNull(memories[id]) { "只能展示本轮检索到的卡片" }
                            JSONObject().put("id", id).put("revision", memory.revision)
                        }
                        val answer = command.optString("answer").trim()
                        require(answer.length <= 2000)
                        val queryDrafts = listOf(JSONObject().put("text", source).put("queryCards", JSONArray(references)).put("answer", answer))
                        if (execute == null) return queryDrafts
                        val outcome = execute.invoke(queryDrafts)
                        executed = queryDrafts
                        outcome.output
                    }
                    "clarify" -> {
                        val verdict = ClarificationSkill.clarification(JSONObject().put("question", command.opt("question"))
                            .put("issue", command.opt("issue")))
                        history.put(AgentTranscript.toolResult(callId, "clarify", JSONObject().put("status", "awaiting_user").put("question", verdict.question)))
                        checkpoint(history)
                        return IntakeReview.unresolved(source, drafts, verdict)
                    }
                    "read" -> {
                        val id = command.getString("id")
                        val card = read(id)
                        require(card.id == id && !card.textTruncated) { "读取卡片内容不完整" }
                        memories[id] = card
                        JSONObject().put("card", card.toJson())
                    }
                    "search" -> {
                        searches++
                        val query = command.getString("query").trim()
                        require(query.length <= 300)
                        val offset = command.optInt("offset", 0)
                        require(offset in 0..1000)
                        val results = search(query)
                        val candidates = results.drop(offset).take(10).onEach { memories[it.id] = it }
                        JSONObject().put("candidates", JSONArray(candidates.map(CardMemory::toJson)))
                            .put("hasMore", results.size > offset + candidates.size).put("nextOffset", offset + candidates.size)
                    }
                    "stage" -> {
                        check(!committed) { "本轮写入已完成，不能重复写入" }
                        stage(command)
                    }
                    "finish" -> {
                        check(!committed) { "本轮写入已完成，使用complete结束" }
                        IntakeReview.validate(source, drafts, memories)
                        if (execute == null) return drafts.toList()
                        val outcome = execute.invoke(drafts.toList())
                        executed = drafts.toList()
                        committed = outcome.committed
                        if (outcome.concluded) {
                            history.put(AgentTranscript.toolResult(callId, "submit", outcome.output))
                            checkpoint(history)
                            return drafts.toList()
                        }
                        outcome.output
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
