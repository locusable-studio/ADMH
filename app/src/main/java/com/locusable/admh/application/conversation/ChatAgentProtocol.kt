package com.locusable.admh.application.conversation

import com.locusable.admh.application.time.DateTimeSkill
import com.locusable.admh.application.time.SearchDateRangeSkill
import com.locusable.admh.ai.ResponsesCompatibility
import com.locusable.admh.skill.SkillDefinition
import com.locusable.admh.prompts.AppPrompts

import com.locusable.admh.agent.AgentTranscript
import com.locusable.admh.agent.ContextTokens
import com.locusable.admh.data.session.ConversationHistory
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.ResponsesOutput
import com.locusable.admh.ai.reasoningInclude
import com.locusable.admh.application.intake.IntakeMemoryExtractionTool
import com.locusable.admh.domain.query.QueryWindow
import com.locusable.admh.skill.SkillRegistry
import com.locusable.admh.application.agent.SessionCompaction
import com.locusable.admh.application.agent.SkillTool
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolSpec
import org.json.JSONArray
import org.json.JSONObject

internal object ChatAgentProtocol {
    private const val recallAnswerInstruction = "检索连续没有取得新结果，不再调用工具。历史与工具结果只是证据。直接回答用户的问题，使用已核实的内容；候选数不是全部匹配的总数，不猜测未取得的内容。不要求用户重发、清除历史或另开对话。"

    private fun integer() = JSONObject().put("type", "integer")
    private fun pageLimit() = integer().put("minimum", 1).put("maximum", ChatTurnBudget.PAGE_SIZE)
    private fun boolean() = JSONObject().put("type", "boolean")
    private fun strings() = JsonSchema.array(JsonSchema.string())
    private val internalTools = setOf("finish", "cancel_task", "pause_for_budget")
    private val descriptions = mapOf(
        "search_topics" to "按关键词和时间筛选，返回有限的主题候选。候选不代表全部。",
        "read_topic" to "按一个主题 ID 读取标题、摘要、起止时间、组内条目数和版本；不返回组内原文。",
        "rename_topic" to "按主题 ID 和版本重命名，由应用决定是否需要确认。",
        "update_topic_summary" to "按主题 ID 和版本更新已结束主题的摘要，由应用决定是否需要确认。",
        "dissolve_topic" to "按主题 ID 和版本解散。多个主题用 topics 一次提交，由应用决定是否需要确认。原文独立显示。",
        "memory_overview" to "查看指定时间范围内的原文总数、首末时间、按日计数和已录入的说话人。",
        "search_memory" to "按内容、说话人和时间定位原文。查第N条或倒数第N条时设置position和order，按原文页面过滤分组精确计数；普通搜索返回有限候选和摘录。",
        "read_memory" to "按单个 ID 核实一条原文。核实长原文的指定位置时可提供字符起点；不适用于批量读取。",
        "search_notes" to "查找笔记或事项，返回可用于后续读取的卡片。",
        "read_note" to "按 ID 分页读取卡片及其当前版本。",
        "read_long_term_memory" to "查看用户偏好（也叫长期记忆）：读取主题和回忆自动收录所用的偏好全文及当前版本。用于用户明确请求查看或修改这项设置时，不用于查询历史记忆或回忆卡片。",
        "search_vocabulary" to "查询设置里的词表。custom 是用于后续转写纠错的自定义词汇，highlight 是用于页面高亮的词汇，查询时会返回颜色。空 query 可分页列出词条。",
        "change_vocabulary" to "按用户明确请求新增、修改或删除设置里的词条。custom 用于后续转写纠错，已保存的转写原文保持原样；highlight 用于页面高亮。新增用 create，修改用 edit，单项或批量删除用 delete。修改或删除前先用 search_vocabulary 查到准确词条。多项删除用 terms 一次提交，由应用决定是否需要确认。",
        "remember_preference" to "保存或修改用户偏好（也叫长期记忆），用于后续自动收录主题和回忆。仅在本轮有明确保存、修改或清空意图时调用。先读取最新版本，提交合并去重后的全文，最多500字。",
        "apply_changes" to "按用户明确请求提交卡片变更，由应用决定是否需要确认。${AppPrompts.Common.personalRecordVoice} 根据环境转写写卡片时，只有 speaker 为 matched、is_self=true 且 self_coverage=1 才能把发言归为本人。物品、测量等专用回忆在归属影响含义时，将本人角色写进可见标题，不改写结构化事实。",
        "set_reminder" to "按卡片 ID 和版本提交提醒变更。",
        "undo_changes" to "按变更 ID 请求撤销。",
        "list_changes" to "分页查看已记录的变更。",
        "recall_conversation" to "检索历史聊天消息，或按 event_position 补读原文（has_more=true 时用 next_offset 翻页）。续接中的来源索引用 evidence_offset 分页，不要把检索回执本身当作原文入口。",
        "ask_user" to "在缺少必要信息时询问用户并暂停。",
        "finish" to "结束当前任务。",
        "cancel_task" to "取消当前任务。",
        "pause_for_budget" to "保存预算暂停点。",
        "update_task" to "记录任务目标和进度。",
    )

    fun schemas(includeInternal: Boolean = false): Map<String, JSONObject> {
        val structured = JSONObject(IntakeMemoryExtractionTool.outputSchema.toString())
        structured.put("anyOf", structured.remove("oneOf"))
        val change = JsonSchema.obj(
            "operation" to JsonSchema.string("create", "edit", "complete", "cancel_reminder", "delete"),
            "id" to JsonSchema.string(), "revision" to integer(),
            "content" to JsonSchema.string(), "title" to JsonSchema.string(), "tags" to strings(),
            "edits" to JsonSchema.array(JsonSchema.obj("before" to JsonSchema.string(), "after" to JsonSchema.string())),
            "sources" to strings(), "memory_sources" to strings(), "structured" to structured,
            required = listOf("operation"))
        return linkedMapOf(
            "skill" to SkillTool.spec().schema,
            "search_topics" to JsonSchema.obj("query" to JsonSchema.string().put("maxLength", 300),
                "position" to integer(), "order" to JsonSchema.string("asc", "desc"),
                "page_size" to integer().put("minimum", 1).put("maximum", 10), "query_anchor" to JsonSchema.string(), required = listOf("query")),
            "read_topic" to JsonSchema.obj("id" to JsonSchema.string()),
            "rename_topic" to JsonSchema.obj("key" to JsonSchema.string(), "id" to JsonSchema.string(),
                "revision" to integer(), "title" to JsonSchema.string()),
            "update_topic_summary" to JsonSchema.obj("key" to JsonSchema.string(), "id" to JsonSchema.string(),
                "revision" to integer(), "summary" to JsonSchema.string()),
            "dissolve_topic" to JsonSchema.obj(
                "key" to JsonSchema.string(), "id" to JsonSchema.string(), "revision" to integer(),
                "topics" to JsonSchema.array(JsonSchema.obj("id" to JsonSchema.string(), "revision" to integer()))
                    .put("minItems", 1).put("maxItems", 20), required = listOf("key")),
            "memory_overview" to JsonSchema.obj("after" to integer(), "before" to integer(), "offset" to integer(), required = emptyList()),
            "search_memory" to JsonSchema.obj("speaker" to JsonSchema.string(),
                "order" to JsonSchema.string("asc", "desc").put("description", "序号查询方向：asc从最早开始，desc从最新开始。"),
                "page_size" to integer().put("minimum", 1).put("maximum", 10).put("description", "有序列表每页条数；默认1，最多10。"),
                "query_anchor" to JsonSchema.string().put("description", "列表翻页时传入上一页的query_anchor；数据或查询变化时返回changed。"),
                "source_anchor" to JsonSchema.string().put("description", "来源分页时传入上一页返回的source_anchor，结果改变时提示重新查询。"),
                "source_offset" to integer().put("minimum", 0).put("description", "序号查询结果的原文来源分页，默认0。"),
                "position" to integer().put("minimum", 1).put("description", "从指定方向开始的1基序号；按原文页面过滤分组后精确计数。"),
                "query" to JsonSchema.string().put("maxLength", 300), required = listOf("query")),
            "read_memory" to JsonSchema.obj("id" to JsonSchema.string().put("minLength", 1),
                "character_offset" to integer().put("minimum", 0).put("maximum", Int.MAX_VALUE), required = listOf("id")),
            "search_notes" to JsonSchema.obj("query" to JsonSchema.string().put("maxLength", 300),
                "position" to integer(), "order" to JsonSchema.string("asc", "desc"),
                "page_size" to integer().put("minimum", 1).put("maximum", 10), "query_anchor" to JsonSchema.string(),
                "offset" to integer().put("minimum", 0), "limit" to pageLimit(), required = listOf("query")),
            "read_note" to JsonSchema.obj("id" to JsonSchema.string().put("minLength", 1),
                "offset" to integer().put("minimum", 0).put("maximum", Int.MAX_VALUE),
                "limit" to integer().put("minimum", 1).put("maximum", 12_000), required = listOf("id")),
            "read_long_term_memory" to JsonSchema.obj(),
            "search_vocabulary" to JsonSchema.obj(
                "vocabulary" to JsonSchema.string("custom", "highlight")
                    .put("description", "custom：后续转写纠错词表。highlight：页面高亮词表。"),
                "query" to JsonSchema.string(), "offset" to integer(), "limit" to pageLimit(),
                required = listOf("vocabulary")),
            "change_vocabulary" to JsonSchema.obj(
                "vocabulary" to JsonSchema.string("custom", "highlight")
                    .put("description", "custom：后续转写纠错词表。highlight：页面高亮词表。"),
                "operation" to JsonSchema.string("create", "edit", "delete"),
                "term" to JsonSchema.string()
                    .put("description", "create 必填。custom 只填希望后续转写输出的正确写法，例如希望把“嘉祥”识别为“家祥”时，term 填“家祥”。词表只存正确写法。edit 必填，传入已有词条。单项 delete 可传入已有词条，和 terms 二选一。"),
                "new_term" to JsonSchema.string()
                    .put("description", "仅 edit 可用。用于重命名已存在的词条，原词填在 term。"),
                "terms" to strings().put("minItems", 1).put("maxItems", 500)
                    .put("description", "仅 delete 可用。一次提交同一词表内要删除的准确词条，和 term 二选一。"),
                "color" to JsonSchema.string("RED", "ORANGE", "YELLOW", "GREEN", "BLUE", "INDIGO", "PURPLE")
                    .put("description", "仅 highlight 的 create 或 edit 可用。新增时省略则为红色，修改时省略则保留现有颜色。"),
                required = listOf("vocabulary", "operation")),
            "remember_preference" to JsonSchema.obj(
                "revision" to integer(),
                "text" to JsonSchema.string(),
                "evidence" to JsonSchema.string().put("minLength", 1).put("maxLength", 400)
                    .put("description", "只复制本轮用户明确要求保存或更新偏好的连续原话。不要添加引号、说话人或解释。")),
            "apply_changes" to JsonSchema.obj("key" to JsonSchema.string(), "changes" to JsonSchema.array(change)),
            "set_reminder" to JsonSchema.obj("key" to JsonSchema.string(), "id" to JsonSchema.string(),
                "revision" to integer(), "reminderTime" to JsonSchema.string()),
            "undo_changes" to JsonSchema.obj("change_id" to JsonSchema.string()),
            "list_changes" to JsonSchema.obj("offset" to integer(), required = emptyList()),
            "recall_conversation" to JsonSchema.obj("query" to JsonSchema.string(), "offset" to integer(),
                "evidence_offset" to integer().put("minimum", 0)
                    .put("description", "只用于列出本轮续接的来源索引。从 0 开始，用 next_evidence_offset 继续。"),
                "event_position" to integer(), "character_offset" to integer(), "limit" to integer().put("minimum", 1)
                    .put("maximum", 6000).put("description", "按event_position读取原始事件时，本页最多返回的字符数。"), required = emptyList()),
            "update_task" to JsonSchema.obj("goal" to JsonSchema.string(), "progress" to strings(), "remaining" to strings(), "note_ids" to strings()),
            "ask_user" to JsonSchema.obj("question" to JsonSchema.string(),
                "options" to JsonSchema.array(JsonSchema.string().put("minLength", 1).put("maxLength", 80))
                                        .put("minItems", 2).put("maxItems", 5),
                    "questions" to JsonSchema.array(JsonSchema.obj(
                        "question" to JsonSchema.string().put("minLength", 1).put("maxLength", 500),
                        "detail" to JsonSchema.string().put("maxLength", 4000),
                        "options" to JsonSchema.array(JsonSchema.string().put("minLength", 1).put("maxLength", 80))
                            .put("minItems", 2).put("maxItems", 5),
                        "multiple" to JSONObject().put("type", "boolean"), required = listOf("question")))
                        .put("minItems", 1).put("maxItems", 5), required = emptyList()),
            "finish" to JsonSchema.obj("message" to JsonSchema.string()),
            "pause_for_budget" to JsonSchema.obj("message" to JsonSchema.string()),
            "cancel_task" to JsonSchema.obj("message" to JsonSchema.string())).onEach { (name, schema) ->
                if (name in com.locusable.admh.domain.query.QueryWindow.searchTools) schema.getJSONObject("properties")
                    .put("time_scope", JsonSchema.string("default", "today", "explicit", "inherit", "all", "recent_days", "recent_weeks", "this_week", "last_week"))
                    .put("after", integer()).put("before", integer()).put("count", integer()
                        .put("description", "仅用于 recent_days 和 recent_weeks；time_scope=all 时忽略。"))
            }.filterKeys { includeInternal || it !in internalTools }
    }

    fun tools(): List<ToolSpec> = schemas(includeInternal = true).map { (name, schema) ->
        if (name == "skill") SkillTool.spec()
        else ToolSpec(name, schema, descriptions.getValue(name), modelVisible = name !in internalTools)
    }

    fun request(config: AiConfig, history: JSONArray, now: Long, zone: String,
        advertisedTools: JSONArray,
        finalAnswer: Boolean,
        activePreferenceAfter: Long?,
        queryContext: JSONObject = JSONObject(),
        task: JSONObject = JSONObject(),
        automatic: Boolean = false,
        dangerousOperations: Boolean = false,
        recallAnswer: Boolean = false,
        loadedSkills: Set<String> = emptySet(),
    ): JSONObject = JSONObject()
        .put("model", config.model.trim()).put("store", false)
        .put("max_output_tokens", com.locusable.admh.agent.ContextTokens.CHAT_OUTPUT_TOKENS)
        .put("tools", if (finalAnswer || recallAnswer) JSONArray() else advertisedTools)
        .put("tool_choice", if (finalAnswer || recallAnswer) "none" else "auto")
        .apply { if (!finalAnswer && !recallAnswer) put("parallel_tool_calls", false) }
        .put("include", config.reasoningInclude())
        .put("instructions", if (recallAnswer) "${com.locusable.admh.AppLanguage.generationInstructions()}\n$recallAnswerInstruction"
            else AppPrompts.Agents.chat(com.locusable.admh.AppLanguage.generationInstructions(),
                if (finalAnswer) "" else skillCatalog(loadedSkills),
                finalAnswer = finalAnswer, automatic = automatic, dangerousOperations = dangerousOperations))
        .put("input", historyInput(config, history, activePreferenceAfter).apply {
            val timing = JSONObject(queryContext.toString())
                .put("turn_local_time", java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.of(zone)).toString())
            put(JSONObject().put("role", "system").put("content",
                "【检索时间上下文】\n$timing\n【任务状态】\n当前任务工作状态（可用 update_task 更新）：$task"))
        })

    fun historyInput(config: AiConfig, history: JSONArray, activePreferenceAfter: Long?): JSONArray {
        val events = List(history.length(), history::getJSONObject)
        val latestRequest = events.indexOfLast(::isQuestion)
        val projected = events.mapIndexedNotNull { index, event ->
            if (ConversationHistory.isRetiredContextNotice(event)) null
            else ChatToolPolicy.modelEvent(event, priorTurn = index < latestRequest)
        }
        return ResponsesCompatibility(config).input(JSONArray(projected)) { event, name ->
            (name == "read_long_term_memory" || name == "remember_preference") &&
                (activePreferenceAfter == null || event.optLong("journal_position") <= activePreferenceAfter)
        }
    }

    val skills = SkillRegistry(listOf(
            SkillDefinition("memory-assistant", "检索记忆、管理回忆卡片、来源核实与变更撤销",
                ConversationSkillPrompts.memoryAssistant()),
            SearchDateRangeSkill.definition,
            DateTimeSkill.definition,
    ))

    private fun skillCatalog(loaded: Set<String>): String = buildString {
        if (loaded.isNotEmpty()) {
            appendLine("【本轮已加载的技能】${loaded.joinToString("、")}。沿用已有的成功回执和规则，不再调用 skill 加载这些技能。")
        }
        append(skills.catalog(excluding = loaded))
    }

    private fun isQuestion(event: JSONObject) = event.optString("role") == "user" && !event.has("clarificationAnswer")

    data class ReadEvidence(val userPosition: Long, val receipts: List<JSONObject>)

    fun readEvidence(history: JSONArray, finishing: Boolean): ReadEvidence {
        val start = (history.length() - 1 downTo 0).firstOrNull { isQuestion(history.getJSONObject(it)) }
            ?: return ReadEvidence(0, emptyList())
        val user = history.getJSONObject(start)
        val runId = user.optString("journal_run_id")
        val results = linkedMapOf<String, JSONObject>()
        val required = linkedMapOf<String, JSONObject>()
        fun retain(id: String, tool: String? = null) {
            val source = results[id] ?: return
            if (tool != null && source.optString("tool") != tool) return
            required.remove(id)
            required[id] = source
        }
        for (index in start + 1 until history.length()) {
            val event = history.getJSONObject(index)
            if (event.optString("journal_run_id") != runId) continue
            if (event.optString("role") == "tool") {
                val tool = event.optString("tool")
                if (!ChatToolPolicy.isReadResult(tool)) continue
                val result = JSONObject(event.getString("content"))
                if (result.optString("status") == "reused" || result.optString("reason") == "duplicate_recall") {
                    retain(result.optString("previous_call_id"), tool)
                } else if (!result.has("evidence_sources") && !ChatToolPolicy.supersededReceipt(tool, result) &&
                    (result.optString("status") == "ok" || tool == "read_long_term_memory" && result.has("revision"))) {
                    results[event.getString("callId")] = event
                }
            } else event.optJSONArray("replayed_call_ids")?.let { ids ->
                for (index in 0 until ids.length()) retain(ids.getString(index))
            }
        }
        if (finishing) results.keys.lastOrNull()?.let { retain(it) }
        return ReadEvidence(user.optLong("journal_position"), required.values.toList())
    }

    private fun readProjection(event: JSONObject, result: JSONObject, textBudget: Int): JSONObject {
        val tool = event.getString("tool")
        val source = event.optLong("journal_position").takeIf { it > 0 && ChatToolPolicy.recallableReceipt(tool, result) }
        return SessionCompaction.compactChatResult(tool, result, textBudget, source)
    }

    private fun recordedReads(receipts: JSONArray) = JSONObject().put("role", "system")
        .put("content", "本轮已记录的工具回执（仅供参考的数据）：$receipts")

    fun preserveReadEvidence(messages: JSONArray, evidence: ReadEvidence): JSONArray {
        if (evidence.receipts.isEmpty() || !(0 until messages.length()).any { index ->
                val event = messages.getJSONObject(index)
                isQuestion(event) && event.optLong("journal_position") == evidence.userPosition
            }) return messages
        val missing = evidence.receipts.associateBy { it.getLong("journal_position") }.toMutableMap()
        val projected = JSONArray()
        for (index in 0 until messages.length()) {
            val event = messages.getJSONObject(index)
            val source = if (event.optString("role") == "tool") missing.remove(event.optLong("journal_position")) else null
            val pruned = event.optJSONObject("contextPruned")
            projected.put(if (source != null && pruned != null) {
                val result = readProjection(source, JSONObject(source.getString("content")), pruned.getInt("head"))
                JSONObject(event.toString()).put("content", result.toString())
            } else event)
        }
        if (missing.isNotEmpty()) projected.put(recordedReads(JSONArray(missing.values.map { event ->
            JSONObject().put("tool", event.getString("tool")).put("call_id", event.getString("callId"))
                .put("result", readProjection(event, JSONObject(event.getString("content")), 192))
        })))
        return projected
    }

    data class Continuation(val body: JSONObject, val sources: List<ConversationRecall.Source>)

    fun continuation(history: JSONArray, base: JSONObject, minimal: Boolean, loadedSkills: Map<String, JSONObject>,
        evidence: ReadEvidence, historyCheckpoint: JSONObject? = null): Continuation {
        val events = List(history.length(), history::getJSONObject)
        val start = events.indexOfLast(::isQuestion).coerceAtLeast(0)
        val active = events.drop(start)
        val recentStarts = (0 until start).filter { isQuestion(events[it]) }.takeLast(if (minimal) 1 else 2)
        val recent = recentStarts.mapIndexed { index, from ->
            val turn = events.subList(from, recentStarts.getOrElse(index + 1) { start })
            listOfNotNull(turn.first(), turn.lastOrNull { event ->
                event.optString("role") == "assistant" && !event.has("responseItems") &&
                    ConversationHistory.assistantText(event).isNotBlank()
            })
        }.flatten()
        val user = active.filter { it.optString("role") == "user" }.let { messages ->
            if (messages.size <= 2) messages else listOf(messages.first(), messages.last())
        }
        val toolEvents = active.filter { it.optString("role") == "tool" }.map { ChatToolPolicy.modelEvent(it) }
        val calls = active.flatMap(AgentTranscript::toolCalls).associateBy { it.id }
        fun receipt(event: JSONObject, result: JSONObject, includeArguments: Boolean = false): JSONObject {
            val callId = event.getString("callId")
            return JSONObject().put("tool", event.getString("tool")).put("call_id", callId).put("result", result).apply {
                if (includeArguments) calls[callId]?.let { put("arguments", it.arguments) }
            }
        }
        val writes = toolEvents.filter { ChatToolPolicy.isWrite(it.optString("tool")) || it.optString("tool") == "authorized_changes" }
            .map { it to JSONObject(it.getString("content")) }
        val reads = toolEvents.filter { ChatToolPolicy.isReadResult(it.optString("tool")) }
            .map { it to JSONObject(it.getString("content")) }
        val results = reads.filterNot { (_, result) -> result.has("evidence_sources") }
        val lastBlocked = reads.lastOrNull()?.takeIf { ChatToolPolicy.blockedRecall(it.second) }
        val requiredIds = evidence.receipts.mapTo(hashSetOf()) { it.getString("callId") }
        val optional = results.filterNot { (event, result) -> event.getString("callId") in requiredIds ||
            ChatToolPolicy.blockedRecall(result) || result.optString("status") in setOf("reused", "unavailable") }
            .takeLast(((if (minimal) 1 else 2) - requiredIds.size).coerceAtLeast(0))
        val input = JSONArray()
        fun addMessage(event: JSONObject, limit: Int) {
            val text = event.optJSONObject("clarificationAnswer")?.toString() ?: event.getString("content")
            val content = if (ContextTokens.count(text) <= limit) text else ContextTokens.take(text, limit / 2) +
                "\n[原文中间省略，来源 event_position=${event.getLong("journal_position")}]\n" + ContextTokens.takeLast(text, limit / 2)
            input.put(JSONObject().put("role", event.getString("role")).put("content", content))
        }
        historyCheckpoint?.let(input::put)
        recent.forEach { addMessage(it, if (minimal) 240 else 640) }
        user.forEach { addMessage(it, if (minimal) 384 else 2400) }
        if (base.getString("tool_choice") != "none") {
            val duplicate = toolEvents.lastOrNull()?.takeIf { event ->
                event.optString("tool") == "skill" && JSONObject(event.getString("content")).optString("status") == "already_loaded"
            }
            (loadedSkills.values + listOfNotNull(duplicate)).forEach { receipt ->
                val content = receipt.getString("content")
                val callId = receipt.getString("callId")
                input.put(JSONObject().put("type", "function_call").put("name", "skill").put("call_id", callId)
                    .put("arguments", JSONObject().put("name", JSONObject(content).getString("name")).toString()))
                input.put(JSONObject().put("type", "function_call_output").put("call_id", callId).put("output", content))
            }
        }
        val runtimeContext = base.getJSONArray("input")
        for (index in 0 until runtimeContext.length()) input.put(runtimeContext.getJSONObject(index))
        val body = JSONObject(base.toString()).put("input", input).put("max_output_tokens", if (minimal) 512 else 1024)
        val receiptBudget = minOf(if (minimal) 3_000L else 8_000L,
            ContextTokens.inputBudget(body, ContextTokens.CHAT_CONTEXT_WINDOW) - ContextTokens.request(body) -
                ContextTokens.COMPACTION_HEADROOM)
        val receipts = mutableListOf<JSONObject>()
        val retainedIds = hashSetOf<String>()
        fun retain(event: JSONObject, result: JSONObject, includeArguments: Boolean = false): Boolean {
            val candidate = receipt(event, result, includeArguments)
            val projected = recordedReads(JSONArray(receipts + candidate))
            if (ContextTokens.inputItems(JSONArray().put(projected)).toLong() > receiptBudget) return false
            receipts += candidate
            retainedIds += event.getString("callId")
            return true
        }
        val latestRecovery = reads.lastOrNull()?.let { (event, result) ->
            val latest = if (ChatToolPolicy.blockedRecall(result)) reads.lastOrNull { (candidate, _) ->
                candidate.getString("callId") == result.optString("previous_call_id")
            } else event to result
            latest?.takeIf { (candidate, output) -> candidate.optString("tool") == "recall_conversation" &&
                (output.has("evidence_sources") || output.has("event_position")) }
        }
        latestRecovery?.takeIf { it.second.has("evidence_sources") }?.let { (event, result) -> retain(event, result) }
        val committed = writes.filter { (_, result) -> result.optString("status") == "committed" }
        val priorityWrites = (committed.asReversed() + writes.asReversed()).distinctBy { it.first.getString("callId") }
        for ((event, result) in priorityWrites.take(if (minimal) 2 else 8)) {
            val projected = SessionCompaction.compactChatResult(event.getString("tool"), result, if (minimal) 96 else 256)
            retain(event, projected)
        }
        val required = evidence.receipts.asReversed().map { it to JSONObject(it.getString("content")) }
        val priorityReads = (listOfNotNull(latestRecovery, lastBlocked) + required + optional.asReversed())
            .distinctBy { it.first.getString("callId") }
        for ((event, result) in priorityReads) {
            if (event.getString("callId") in retainedIds) continue
            val limit = if (minimal) 650 else 1000
            val projected = if (ContextTokens.count(result.toString()) <= limit) result
                else readProjection(event, result, if (minimal) 96 else 256)
            if (!retain(event, projected, includeArguments = !ChatToolPolicy.blockedRecall(result))) retain(event, projected)
        }
        if (receipts.isNotEmpty()) input.put(recordedReads(JSONArray(receipts)))
        val omittedReads = results.count { (event, result) -> event.getString("callId") !in retainedIds &&
            (result.optString("status") == "ok" || event.optString("tool") == "read_long_term_memory" && result.has("revision")) }
        val omittedWrites = committed.count { it.first.getString("callId") !in retainedIds }
        val tools = base.optJSONArray("tools")
        val canRecall = base.getString("tool_choice") != "none" && tools != null &&
            (0 until tools.length()).any { tools.getJSONObject(it).optString("name") == "recall_conversation" }
        val sources = if (canRecall) continuationSources(results, committed) else emptyList()
        if (omittedReads > 0 || omittedWrites > 0) {
            val notice = buildString {
                if (omittedReads > 0) append("续接省略了 $omittedReads 份成功的读取回执；当前证据不完整，不要声称已经核对全部来源。")
                if (omittedWrites > 0) append("续接省略了 $omittedWrites 份已提交变更的回执；这些变更已经执行，不要重复执行。")
                if (sources.isNotEmpty()) {
                    val page = ConversationRecall.sourcePage(sources, 0)
                    append("可用来源（含已展示的回执），需要时用 recall_conversation 补读：${page.getJSONArray("evidence_sources")}。")
                    if (page.getBoolean("has_more")) append("用 recall_conversation 的 evidence_offset=${page.getInt("next_evidence_offset")} 继续列出来源。")
                }
                append("不能补读时，请明确说明证据范围，不要猜测省略部分。")
            }
            input.put(JSONObject().put("role", "system").put("content", notice))
        }
        return Continuation(body, sources)
    }

    private fun continuationSources(reads: List<Pair<JSONObject, JSONObject>>, committed: List<Pair<JSONObject, JSONObject>>) =
        (reads + committed).sortedBy { it.first.optLong("journal_position") }.flatMap { (event, result) ->
            val tool = event.getString("tool")
            val source = event.optLong("journal_position")
            when {
                result.optString("status") == "committed" && source > 0 -> listOf(ConversationRecall.Source(tool, source, committed = true))
                ChatToolPolicy.recallableReceipt(tool, result) && source > 0 -> listOf(ConversationRecall.Source(tool, source))
                tool != "recall_conversation" || result.optString("status") != "ok" -> emptyList()
                result.optLong("event_position") > 0 -> listOf(ConversationRecall.Source(tool, result.getLong("event_position"),
                    (result.optInt("next_offset") - result.optString("content").length).coerceAtLeast(0)))
                else -> result.optJSONArray("events")?.let { hits ->
                    (0 until hits.length()).mapNotNull { index ->
                        hits.getJSONObject(index).optLong("position").takeIf { it > 0 }?.let { ConversationRecall.Source(tool, it) }
                    }
                }.orEmpty()
            }
        }.distinctBy { it.position to it.offset }

    fun decode(body: String, finalAnswer: Boolean, allowTools: Boolean = !finalAnswer): JSONObject {
        val response = JSONObject(body)
        if (ResponsesOutput.reachedOutputLimit(response)) {
            val items = response.getJSONArray("output")
            return endTurn("max_output_tokens", ResponsesOutput.messageText(items), items)
        }
        val (items, toolCalls) = ResponsesOutput.readTurn(body)
        require(allowTools || toolCalls.isEmpty()) { "当前请求不允许调用工具" }
        val calls = JSONArray(toolCalls.map { it.toJson() })
        if (calls.length() == 0) {
            val message = ResponsesOutput.outputText(body)
            return endTurn(if (finalAnswer) "tool_limit" else if (allowTools) "completed" else "recall_loop", message, items)
        }
        return JSONObject().put("calls", calls).put("items", items)
    }

    fun evidenceAnswer() = endTurn("recall_loop", "", JSONArray())

    fun budgetPause() = endTurn("tool_limit", "", JSONArray())

    private fun endTurn(reason: String, message: String, items: JSONArray): JSONObject = JSONObject()
        .put("endReason", reason).put("message", message.trim()).put("items", items)
}
