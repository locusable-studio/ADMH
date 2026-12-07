package com.locusable.admh.agent

import com.locusable.admh.tools.ToolBatch
import com.locusable.admh.tools.ToolCall
import com.locusable.admh.tools.ToolStep
import com.locusable.admh.tools.ToolsService
import com.locusable.admh.tools.ToolValidationException
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

internal data class AgentStep<T : Any>(val output: JSONObject, val completed: T? = null)

internal class SessionCompletion<T : Any>(
    val snapshot: (T) -> JSONObject,
    val restore: (JSONObject) -> T,
)

internal class ToolDecision private constructor(val event: JSONObject, val calls: List<ToolCall>) {
    fun retain(fresh: List<ToolCall>): ToolDecision = response(
        ToolBatch.retainCalls(event.getJSONArray("responseItems"), fresh), fresh,
        event.optString("responseRoute"), event.getJSONArray("advertised_tools"),
    )

    companion object {
        fun response(items: JSONArray, calls: List<ToolCall>, route: String, advertised: JSONArray): ToolDecision {
            val command = JSONObject().put("tool", if (calls.isEmpty()) "_response" else "_parallel")
                .put("_responseItems", items).put("_responseRoute", route)
            val event = JSONObject().put("role", "assistant").put("content", "").put("responseItems", items)
                .put("responseRoute", route.takeIf(String::isNotBlank)).put("pending_command", command.toString())
                .put("pending_id", calls.firstOrNull()?.id ?: java.util.UUID.randomUUID().toString())
                .put("advertised_tools", JSONArray(advertised.toString()))
            return ToolDecision(event, calls)
        }

        fun command(raw: String, advertised: JSONArray): ToolDecision {
            val parsed = runCatching { JSONObject(raw) }.getOrNull()
            val special = parsed?.optString("tool") in setOf("_response", "_parallel") && parsed?.has("_callId") == false
            val id = parsed?.optString("_callId").orEmpty().ifBlank { java.util.UUID.randomUUID().toString() }
            val command = if (special || parsed == null) raw else parsed.put("_callId", id).toString()
            val event = JSONObject().put("role", "assistant")
                .put("responseRoute", parsed?.optString("_responseRoute")?.takeIf(String::isNotBlank))
            if (special) event.put("content", "").put("responseItems", parsed!!.getJSONArray("_responseItems"))
            else event.put("callId", id).put("content", command)
            event.put("pending_command", command).put("pending_id", id)
                .put("advertised_tools", JSONArray(advertised.toString()))
            return ToolDecision(event, PendingResponse.restore(0, event).calls)
        }
    }
}

private data class PendingResponse(val eventIndex: Int, val calls: List<ToolCall>) {
    companion object {
        fun restore(index: Int, event: JSONObject): PendingResponse {
            val raw = event.getString("pending_command")
            val id = event.getString("pending_id")
            val command = runCatching { JSONObject(raw) }.getOrNull()
            val calls = when {
                command == null -> listOf(ToolCall(id, "invalid", JSONObject()
                    .put("_argumentError", "命令必须为合法 JSON，参数类型必须正确")))
                !command.has("_callId") && command.optString("tool") in setOf("_response", "_parallel") -> {
                    val items = command.getJSONArray("_responseItems")
                    buildList {
                        for (position in 0 until items.length()) {
                            val item = items.getJSONObject(position)
                            if (item.optString("type") != "function_call") continue
                            add(ToolCall.fromResponseItem(item))
                        }
                    }
                }
                else -> {
                    val name = command.optString("tool", "invalid")
                    if (!command.has("tool")) command.put("_argumentError", "命令缺少工具名称")
                    command.remove("tool")
                    command.remove("_callId")
                    command.remove("_responseItems")
                    command.remove("_responseRoute")
                    listOf(ToolCall(id, name, command))
                }
            }
            return PendingResponse(index, calls)
        }
    }
}

private fun PendingResponse.receipts(history: JSONArray): Map<String, JSONObject> =
    (eventIndex + 1 until history.length()).map(history::getJSONObject)
        .filter { it.optString("role") == "tool" }.associateBy { it.getString("callId") }

private fun PendingResponse.closeUnanswered(history: JSONArray, answered: Map<String, JSONObject>) {
    for (call in calls) {
        if (call.id !in answered) history.put(AgentTranscript.toolResult(call.id, call.name,
            ToolBatch.closedResult("cancelled", "任务已结束，此调用未执行")))
    }
}

private fun JSONObject.clearPending() {
    remove("pending_command")
    remove("pending_id")
    remove("advertised_tools")
}

internal fun settleRecoveredToolBatch(history: JSONArray, committed: JSONObject): Boolean {
    val id = committed.getString("callId")
    val name = committed.getString("tool")
    for (index in 0 until history.length()) {
        val event = history.getJSONObject(index)
        if (!event.has("pending_command")) continue
        val batch = PendingResponse.restore(index, event)
        if (batch.calls.none { it.id == id && it.name == name }) continue
        val answered = batch.receipts(history)
        if (answered[id] !== committed) continue
        batch.closeUnanswered(history, answered)
        event.clearPending()
        return true
    }
    return false
}

internal suspend fun <T : Any> runToolSession(
    history: JSONArray,
    next: suspend (JSONArray) -> ToolDecision,
    tools: ToolsService<AgentStep<T>>,
    checkpoint: suspend (JSONArray) -> Unit = {},
    maxSteps: Int? = null,
    onText: suspend () -> T? = { null },
    onToolError: suspend (JSONObject) -> Unit = {},
    completion: SessionCompletion<T>? = null,
    turnStart: Int = 0,
): T {
    require(maxSteps == null || maxSteps > 0)
    require(turnStart in 0..history.length())
    if (completion != null) {
        for (index in history.length() - 1 downTo turnStart) {
            history.getJSONObject(index).optJSONObject("completed_step")?.let { return completion.restore(it) }
        }
    }

    suspend fun runCall(call: ToolCall, step: ToolStep): T? {
        val result = try {
            tools.execute(call, step)
        } catch (error: CancellationException) { throw error }
        catch (error: ModelCallException) { throw error }
        catch (error: java.io.IOException) { throw error }
        catch (error: ToolValidationException) { AgentStep<T>(JSONObject().put("error", error.toJson())) }
        catch (error: IllegalArgumentException) { AgentStep<T>(JSONObject().put("error", error.message)) }
        catch (error: IllegalStateException) { AgentStep<T>(JSONObject().put("error", error.message)) }
        catch (error: org.json.JSONException) { AgentStep<T>(JSONObject().put("error", "命令必须为合法 JSON，参数类型必须正确")) }
        catch (error: Exception) { AgentStep<T>(JSONObject().put("error", error.message ?: "工具执行失败")) }
        if (result.output.has("error")) onToolError(result.output)
        history.put(AgentTranscript.toolResult(call.id, call.name, result.output)
            .put("terminal", result.completed != null))
        return result.completed
    }

    var completed: T? = null
    val journal = object : SessionJournal<ToolDecision, PendingResponse> {
        override suspend fun context() = history

        override suspend fun pending(): PendingResponse? {
            for (index in turnStart until history.length()) {
                val event = history.getJSONObject(index)
                if (event.has("pending_command")) return PendingResponse.restore(index, event)
            }
            return null
        }

        override suspend fun accept(turn: ToolDecision): AcceptedStep<PendingResponse> {
            val index = history.length()
            val previous = (turnStart until index).asSequence().map(history::getJSONObject)
                .flatMap { AgentTranscript.toolCalls(it).asSequence() }.associateBy(ToolCall::id)
            val fresh = ToolBatch.newCalls(turn.calls, previous::get)
            if (fresh.isEmpty() && turn.calls.isNotEmpty()) {
                history.put(JSONObject().put("role", "system")
                    .put("content", "工具调用已完成，请使用已有回执继续。"))
                checkpoint(history)
                return AcceptedStep.Execute(PendingResponse(index, emptyList()))
            }
            history.put(if (fresh.size == turn.calls.size) turn.event else turn.retain(fresh).event)
            checkpoint(history)
            return AcceptedStep.Execute(PendingResponse(index, fresh))
        }

        override suspend fun execute(call: PendingResponse): RunState {
            val (eventIndex, calls) = call
            val decision = history.getJSONObject(eventIndex)
            if (!decision.has("pending_command")) return RunState.RUNNING
            val step = ToolStep(decision.optJSONArray("advertised_tools") ?: tools.schemas())
            val answered = call.receipts(history).toMutableMap()
            if (calls.isEmpty()) {
                completed = onText()
                if (completed == null) history.put(JSONObject().put("role", "system").put("content",
                    "文字不能代替工具执行。使用当前任务声明的工具继续；只有获得真实结果后才能结束。"))
            }
            for ((index, toolCall) in calls.withIndex()) {
                val prior = answered[toolCall.id]
                if (prior != null) {
                    if (!prior.optBoolean("terminal")) continue
                } else {
                    completed = runCall(toolCall, step)
                    answered[toolCall.id] = history.getJSONObject(history.length() - 1)
                    if (completed == null) {
                        if (index < calls.lastIndex) checkpoint(history)
                        continue
                    }
                }
                call.closeUnanswered(history, answered)
                break
            }
            // The terminal result, completion snapshot, and pending cleanup share one checkpoint.
            history.getJSONObject(eventIndex).apply {
                completed?.let { value -> completion?.let { put("completed_step", it.snapshot(value)) } }
                clearPending()
            }
            checkpoint(history)
            return if (completed == null) RunState.RUNNING else RunState.COMPLETED
        }

        override suspend fun pause(reason: String) {
            history.put(JSONObject().put("role", "system").put("content", reason).put("run_state", RunState.PAUSED.name))
            checkpoint(history)
        }
    }
    try {
        AgentLoop.create(journal, next, shouldContinue = { maxSteps == null || it < maxSteps }).run()
    } catch (error: AgentTurnLimitException) {
        history.put(JSONObject().put("role", "system").put("content", error.message).put("run_state", RunState.FAILED.name))
        checkpoint(history)
        throw error
    }
    return completed ?: throw AgentPausedException()
}
