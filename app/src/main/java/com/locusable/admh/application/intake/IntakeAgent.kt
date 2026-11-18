package com.locusable.admh.application.intake

import com.locusable.admh.tools.ToolCall

import com.locusable.admh.agent.*
import com.locusable.admh.domain.conversation.ConversationLimit
import com.locusable.admh.domain.memory.CardMemory
import com.locusable.admh.tools.ToolValidationException
import com.locusable.admh.application.agent.runResultTool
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
        fun snapshot() = JSONObject().put("drafts", JSONArray(drafts)).put("searches", searches)
            .put("memories", JSONArray(memories.values.map { it.toJson() }))
            .put("executed", executed?.let { JSONArray(it) } ?: JSONObject.NULL).put("committed", committed)
        val lastUser = (history.length() - 1 downTo 0).firstOrNull {
            val event = history.getJSONObject(it)
            event.optString("role") == "user" && !event.has("skill_catalog")
        } ?: -1
        val restored = (history.length() - 1 downTo maxOf(0, lastUser)).map { history.getJSONObject(it) }
            .firstOrNull { it.has("intake_state") }?.getJSONObject("intake_state")
        if (restored != null) {
            val savedDrafts = restored.getJSONArray("drafts")
            for (i in 0 until savedDrafts.length()) drafts.add(savedDrafts.getJSONObject(i))
            searches = restored.getInt("searches")
            val savedMemories = restored.getJSONArray("memories")
            for (i in 0 until savedMemories.length()) {
                val memory = CardMemory.fromJson(savedMemories.getJSONObject(i))
                memories[memory.id] = memory
            }
            executed = restored.optJSONArray("executed")?.let { values -> (0 until values.length()).map { values.getJSONObject(it) } }
            committed = restored.getBoolean("committed")
        }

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
                runResultTool(CardExtractionTool, ExtractionInput(text, it, memory, prepare))
            } ?: extract(text, memory)
            else runResultTool(CardMutationTool, MutationInput(text, operation.value, entry.patch, memory))
            intent?.let { draft.put("intent", it.toJson()) }
            IntentTool.validateDraft(draft)
            if (IntakeSkills.directNote(draft)) require(draft.optString("noteText").isNotBlank()) { "明确保存笔记时提供data.contentParts，仅引用需保存内容，去掉保存指令" }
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
        suspend fun dispatch(incoming: JSONObject): AgentStep<List<JSONObject>> {
            var command = incoming

            if (command.getString("tool") == "submit") {
                check(!committed) { "本轮整批写入已完成，不能重复写入；请依据工具结果完成回复或继续检索" }
                val entries = command.getJSONArray("entries")
                CardExtractionTool.validateBatch(source, entries)
                drafts.clear()
                try {
                    for (index in 0 until entries.length()) try {
                        stage(entries.getJSONObject(index))
                    } catch (error: ToolValidationException) {
                        val field = if (error.field == "$") "entries[$index]" else "entries[$index].${error.field}"
                        throw ToolValidationException(error.skill, field, error.message ?: "事项校验失败")
                    }
                } catch (error: Exception) {
                    drafts.clear()
                    throw error
                }
                command = JSONObject().put("tool", "finish")
            }
            val result = when (command.getString("tool")) {
                "read_session" -> SessionHistory.read(history, command.getInt("event"), command.optInt("offset", 0), command.optInt("limit", 4000))
                "skill" -> IntakeSkills.registry().load(command.getString("name"))
                "complete" -> {
                    val completed = checkNotNull(executed) { "尚无执行结果，不能宣称完成；请先调用工具或澄清" }
                    complete?.invoke(completed)
                    return AgentStep(JSONObject().put("status", "completed"), completed)
                }
                "cancel", "acknowledge" -> {
                    val tool = command.getString("tool")
                    return AgentStep(JSONObject().put("status", tool), listOf(JSONObject().put("text", source).put(if (tool == "cancel") "cancelIntake" else "acknowledge", true)))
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
                    if (execute == null) return AgentStep(JSONObject().put("status", "completed"), queryDrafts)
                    val outcome = execute.invoke(queryDrafts)
                    executed = queryDrafts
                    outcome.output
                }
                "clarify" -> {
                    val verdict = ClarificationTool.clarification(JSONObject().put("question", command.opt("question"))
                        .put("issue", command.opt("issue")))
                    return AgentStep(JSONObject().put("status", "awaiting_user").put("question", verdict.question), IntakeReview.unresolved(source, drafts, verdict))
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
                    if (execute == null) return AgentStep(JSONObject().put("status", "validated"), drafts.toList())
                    val outcome = execute.invoke(drafts.toList())
                    executed = drafts.toList()
                    committed = outcome.committed
                    if (outcome.concluded) {
                        return AgentStep(outcome.output, drafts.toList())
                    }
                    outcome.output
                }
                else -> error("未知工具，只支持当前任务声明的工具")
            }
            return AgentStep(result)
        }
        val tools = com.locusable.admh.tools.ToolsService<AgentStep<List<JSONObject>>>()
        val schemas = IntakeProtocol.schemas() + mapOf(
            "stage" to JSONObject().put("type", "object"), "finish" to JSONObject().put("type", "object"))
        schemas.forEach { (name, schema) ->
            tools.register(name, com.locusable.admh.tools.ToolDefinition(schema) { args ->
                dispatch(JSONObject(args.toString()).put("tool", name))
            })
        }
        IntakeSkills.registry().publish(history)
        return runToolSession(history, next = { next(SessionHistory.project(it, "committed=$committed, staged=${drafts.size}")) }, checkpoint = { events ->
            if (events.length() > 0) events.getJSONObject(events.length() - 1).put("intake_state", snapshot())
            checkpoint(events)
        }, onToolError = { drafts.clear() }, onText = {
            executed?.also { complete?.invoke(it) }
        }) { command ->
            val args = JSONObject(command.toString()).apply {
                remove("tool"); remove("_callId"); remove("_responseItems")
            }
            tools.execute(ToolCall(command.optString("_callId"), command.getString("tool"), args))
        }
    }
}
