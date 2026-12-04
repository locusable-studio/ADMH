package com.locusable.admh.agent

import com.locusable.admh.tools.ToolCall
import com.locusable.admh.tools.ToolValidationException
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

internal data class AgentStep<T : Any>(val output: JSONObject, val completed: T? = null)

internal class SessionCompletion<T : Any>(
    val snapshot: (T) -> JSONObject,
    val restore: (JSONObject) -> T,
)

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
                            val args = runCatching { JSONObject(item.getString("arguments")) }.getOrElse {
                                JSONObject().put("_argumentError", "工具参数必须为合法 JSON 对象")
                            }
                            add(ToolCall(item.getString("call_id"), item.getString("name"), args))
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

internal suspend fun <T : Any> runToolSession(
    history: JSONArray,
    next: suspend (JSONArray) -> String,
    checkpoint: suspend (JSONArray) -> Unit = {},
    maxSteps: Int? = null,
    onText: suspend () -> T? = { null },
    onToolError: suspend (JSONObject) -> Unit = {},
    completion: SessionCompletion<T>? = null,
    turnStart: Int = 0,
    execute: suspend (ToolCall) -> AgentStep<T>,
): T {
    require(maxSteps == null || maxSteps > 0)
    require(turnStart in 0..history.length())
    if (completion != null) {
        for (index in history.length() - 1 downTo turnStart) {
            history.getJSONObject(index).optJSONObject("completed_step")?.let { return completion.restore(it) }
        }
    }

    suspend fun runCall(call: ToolCall): T? {
        val result = try {
            require(!call.arguments.has("_argumentError")) { call.arguments.getString("_argumentError") }
            execute(call)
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
    val journal = object : SessionJournal<String, PendingResponse> {
        override suspend fun context() = history

        override suspend fun pending(): PendingResponse? {
            for (index in turnStart until history.length()) {
                val event = history.getJSONObject(index)
                if (event.has("pending_command")) return PendingResponse.restore(index, event)
            }
            return null
        }

        override suspend fun accept(turn: String): AcceptedStep<PendingResponse> {
            val parsed = runCatching { JSONObject(turn) }.getOrNull()
            val special = parsed?.optString("tool") in setOf("_response", "_parallel") && parsed?.has("_callId") == false
            val id = parsed?.optString("_callId").orEmpty().ifBlank { java.util.UUID.randomUUID().toString() }
            val raw = if (special || parsed == null) turn else parsed.put("_callId", id).toString()
            val event = JSONObject().put("role", "assistant")
                .put("responseRoute", parsed?.optString("_responseRoute")?.takeIf(String::isNotBlank))
            if (special) event.put("content", "").put("responseItems", parsed!!.getJSONArray("_responseItems"))
            else event.put("callId", id).put("content", raw)
            val index = history.length()
            history.put(event.put("pending_command", raw).put("pending_id", id))
            checkpoint(history)
            return AcceptedStep.Execute(PendingResponse.restore(index, event))
        }

        override suspend fun execute(call: PendingResponse): RunState {
            val (eventIndex, calls) = call
            val answered = (eventIndex + 1 until history.length()).map { history.getJSONObject(it) }
                .filter { it.optString("role") == "tool" }.associateBy { it.getString("callId") }.toMutableMap()
            var terminated = false
            if (calls.isEmpty()) {
                completed = onText()
                if (completed == null) history.put(JSONObject().put("role", "system").put("content",
                    "文字不能代替工具执行。使用当前任务声明的工具继续；只有获得真实结果后才能结束。"))
            }
            for ((index, toolCall) in calls.withIndex()) {
                val prior = answered[toolCall.id]
                if (prior != null) {
                    if (prior.optBoolean("terminal")) terminated = true
                    continue
                }
                if (terminated) {
                    history.put(AgentTranscript.toolResult(toolCall.id, toolCall.name,
                        JSONObject().put("status", "cancelled").put("message", "任务已结束，此调用未执行")))
                    continue
                }
                completed = runCall(toolCall)
                answered[toolCall.id] = history.getJSONObject(history.length() - 1)
                terminated = completed != null
                if (!terminated && index < calls.lastIndex) checkpoint(history)
            }
            // The terminal result, completion snapshot, and pending cleanup share one checkpoint.
            history.getJSONObject(eventIndex).apply {
                completed?.let { value -> completion?.let { put("completed_step", it.snapshot(value)) } }
                remove("pending_command")
                remove("pending_id")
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
