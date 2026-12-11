package com.locusable.admh.application.agent

import com.locusable.admh.prompts.AppPrompts


import com.locusable.admh.agent.*
import com.locusable.admh.ai.*
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.skill.SkillRegistry
import com.locusable.admh.tools.ToolSpec
import com.locusable.admh.tools.ToolsService
import org.json.JSONArray
import org.json.JSONObject

internal suspend fun <T : Any> runTaskAgent(
    config: AiConfig,
    input: JSONArray,
    skill: ResultTool<JSONObject, T>,
    context: Map<String, Any> = emptyMap(),
    execution: TaskExecution<T> = TaskExecution(),
    fixedInput: Boolean = false,
    trailingInput: JSONObject? = null,
    request: suspend (AiConfig, AiProfile, JSONObject) -> String = ResponsesClient::request,
): T {
    val compatibility = ResponsesCompatibility(config)
    var staged: T? = null
    val commit = execution.commit
    var proposal: JSONObject? = null
    var prepared: JSONObject? = null
    val initialHistory = if (fixedInput) JSONArray() else input
    val history = execution.history ?: JSONArray(initialHistory.toString())
    var requests = (0 until history.length()).count { history.getJSONObject(it).has("model_request_attempt") }
    val call: suspend (JSONObject) -> String = { body ->
        execution.maxRequests?.let { limit ->
            if (requests >= limit) {
                execution.checkpoint(initialHistory)
                throw AgentRequestLimitException(limit)
            }
            history.put(JSONObject().put("model_request_attempt", ++requests))
            execution.checkpoint(history)
        }
        try {
            request(config, AiProfile.GENERAL, body)
        } catch (error: Exception) {
            // Transport errors and provider rejections did not produce a usable model turn.
            val rejected = error is AiHttpException && (error.status in setOf(401, 403, 404, 429) || error.status in 500..599)
            if (execution.maxRequests != null && (error is java.io.IOException || rejected)) {
                history.remove(history.length() - 1)
                requests--
                execution.checkpoint(history)
            }
            throw error
        }
    }
    val definitions = listOf(skill.skill) + skill.supportingSkills
    val skills = SkillRegistry(definitions)
    val taskRules = if (commit != null) skills.instructions() else skills.catalog()
    if (commit == null && !fixedInput) skills.publish(history)
    for (index in 0 until history.length()) {
        val event = history.getJSONObject(index)
        if (event.optString("role") != "tool") continue
        val result = JSONObject(event.getString("content"))
        if (event.optString("tool") == skill.id && result.optString("status") == "committed") {
            val restored = event.optJSONObject("prepared")?.let(skill::restore)
                ?: runResultTool(skill, result.getJSONObject("proposal"))
            if (settleRecoveredToolBatch(history, event)) execution.checkpoint(history)
            return restored
        }
        if (result.has("error")) { proposal = null; prepared = null }
        if (event.optString("tool") == skill.id && result.optString("status") == "validated") {
            proposal = result.getJSONObject("proposal")
            prepared = event.optJSONObject("prepared")
        }
    }
    if (commit == null) proposal?.let { staged = prepared?.let(skill::restore) ?: runResultTool(skill, it) }
    val schemas = linkedMapOf(
        skill.id to skill.outputSchema,
    )
    val supportTools = taskSupportTools(committing = commit != null, fixedInput = fixedInput, sections = context.keys).associateBy { it.name }
    supportTools.forEach { (name, tool) -> schemas[name] = tool.schema }
    require(execution.tools.keys.none { it in schemas })
    execution.tools.forEach { (name, tool) -> schemas[name] = tool.schema }
    suspend fun dispatch(name: String, args: JSONObject): AgentStep<T> {
        if (name == skill.id) {
            staged = null
        }
        return when (name) {
            skill.id -> {
                val result = runResultTool(skill, args)
                val proposal = JSONObject().put("status", "validated").put("proposal", JSONObject(args.toString()))
                    .apply { skill.snapshot(result)?.let { put("_prepared", it) } }
                if (commit != null) AgentStep(proposal, result)
                else {
                    staged = result
                    AgentStep(proposal.put("instruction", "核对提案后调用 finish，或重新调用工具修正。"))
                }
            }
            "read_session" -> AgentStep(SessionHistory.read(history, args.getInt("event"), args.optInt("offset", 0), args.optInt("limit", 4000)))
            "skill" -> AgentStep(SkillTool.load(skills, args))
            "read_context" -> {
                val section = args.getString("section")
                val text = requireNotNull(context[section]) { "未知上下文名称" }.toString()
                val offset = args.optInt("offset", 0)
                val limit = args.optInt("limit", 4000)
                require(offset in 0..text.length && limit in 1000..8000)
                val end = minOf(text.length.toLong(), offset.toLong() + limit).toInt()
                AgentStep(JSONObject().put("section", section).put("content", text.substring(offset, end))
                    .put("offset", offset).put("next_offset", end).put("has_more", end < text.length))
            }
            "finish" -> {
                AgentStep(JSONObject().put("status", "completed"),
                    checkNotNull(staged) { "必须先调用 Skill 并通过校验，不能直接结束" })
            }
            else -> AgentStep(checkNotNull(execution.tools[name]).execute(args))
        }
    }
    val tools = ToolsService<AgentStep<T>>()
    schemas.forEach { (name, schema) ->
        val description = when (name) {
            skill.id -> if (commit != null) "提交完整结果。校验成功后写入并结束任务。" else skill.skill.description
            else -> supportTools[name]?.description ?: execution.tools.getValue(name).description
        }
        tools.register(ToolSpec(name, schema, description)) { call ->
            val step = dispatch(call.name, call.arguments)
            if (commit == null || call.name != skill.id) step
            else {
                val result = checkNotNull(step.completed)
                val receipt = step.output.put("status", "committed").put("tool", call.name).put("call_id", call.id)
                commit(result, receipt)
                AgentStep(receipt, result)
            }
        }
    }
    return runToolSession(history, tools = tools, checkpoint = execution.checkpoint, next = { history ->
        val advertised = tools.schemas()
        val observations = (0 until history.length()).map { history.getJSONObject(it) }
            .filter { it.optString("role") == "tool" }
        val loaded = observations.filter { it.optString("tool") == "skill" }
            .mapNotNull { runCatching { JSONObject(it.getString("content")).optString("name") }.getOrNull()?.takeIf(String::isNotBlank) }.distinct()
        val pages = if (fixedInput) emptyList() else observations.filter { it.optString("tool") == "read_context" }.takeLast(16)
            .mapNotNull { runCatching { JSONObject(it.getString("content")) }.getOrNull() }
            .filter { it.has("section") }.map { "${it.getString("section")}:${it.optInt("offset")}..${it.optInt("next_offset")}" }
        val fixedModelInput = if (fixedInput) {
            // The batch is mandatory evidence, so only execution feedback can fall out of context.
            val feedback = observations.lastOrNull { it.optString("tool") in schemas }
            compatibility.input(input).apply {
                if (feedback != null) {
                    val callId = feedback.optString("callId")
                    val command = (history.length() - 1 downTo 0).asSequence()
                        .map(history::getJSONObject).firstOrNull { callId in AgentTranscript.toolCallIds(it) }
                    val pair = JSONArray()
                    if (command != null) pair.put(command)
                    val items = compatibility.input(pair.put(feedback))
                    for (index in 0 until items.length()) put(items.getJSONObject(index))
                }
            }
        } else null
        val taskContext = buildString {
            if (commit == null) {
                append("【当前执行状态】\nvalidated=${staged != null}, loaded_skills=$loaded, context_pages=$pages")
                if (fixedInput && loaded.isNotEmpty()) append("\n\n").append(skills.instructions(loaded))
            }
            if (!fixedInput && context.isNotEmpty()) append("\n可读取的上下文：").append(context.keys.joinToString())
        }
        fun build(messages: JSONArray, tail: JSONObject? = trailingInput): JSONObject = JSONObject()
            .put("_usage_purpose", "background:${skill.id}")
            .put("model", config.model.trim()).put("store", false)
            .put("max_output_tokens", execution.maxOutputTokens)
            .put("input", (fixedModelInput ?: compatibility.input(messages)).apply {
                if (taskContext.isNotBlank()) put(JSONObject().put("role", "system").put("content", taskContext.trim()))
                if (tail != null) put(tail)
            })
            .put("instructions", AppPrompts.Agents.background(com.locusable.admh.AppLanguage.generationInstructions(),
                commit != null, skill.id, fixedInput, execution.tools.keys.joinToString(), taskRules))
            .put("tools", advertised).put("parallel_tool_calls", false).put("tool_choice", "required")
            .put("include", config.reasoningInclude())
        val response = if (fixedInput) call(build(history))
        else SessionCompaction.complete(SessionCompaction.journal(history), { build(it) }, { events ->
            val snapshot = JSONArray(history.toString())
            for (index in 0 until events.length()) snapshot.put(events.getJSONObject(index))
            execution.checkpoint(snapshot)
        }, call, compactionRequest = { build(it, null) }, call = call)
        val (items, calls) = ResponsesOutput.readTurn(response)
        ToolDecision.response(items, calls, compatibility.route, advertised)
    }, maxSteps = execution.maxSteps, onToolError = {
        staged = null
        execution.onToolFailure(it)
    },
        completion = if (commit != null) null else SessionCompletion(
            snapshot = { JSONObject() },
            restore = { checkNotNull(staged) { "已结束的任务缺少已校验的提案" } },
        ),
    )
}
