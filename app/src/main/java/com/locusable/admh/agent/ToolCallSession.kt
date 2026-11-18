package com.locusable.admh.agent


import com.locusable.admh.tools.ToolCall

import com.locusable.admh.tools.ToolValidationException
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

internal data class AgentStep<T : Any>(val output: JSONObject, val completed: T? = null)

internal suspend fun <T : Any> runToolSession(
    history: JSONArray,
    next: suspend (JSONArray) -> String,
    checkpoint: suspend (JSONArray) -> Unit = {},
    maxSteps: Int? = null,
    onText: suspend () -> T? = { null },
    onToolError: suspend () -> Unit = {},
    execute: suspend (JSONObject) -> AgentStep<T>,
): T {
    require(maxSteps == null || maxSteps > 0)
    suspend fun step(raw: String): T? {
        val response = runCatching { JSONObject(raw) }.getOrNull()
        if (response != null && !response.has("_callId") && response.optString("tool") in setOf("_response", "_parallel")) {
            val items = response.getJSONArray("_responseItems")
            // The response was journaled by accept before execution.
            if (response.getString("tool") == "_response") {
                val completed = onText()
                if (completed != null) {
                    checkpoint(history)
                    return completed
                }
                history.put(JSONObject().put("role", "system").put("content",
                    "文字不能代替工具执行。使用当前任务声明的工具继续；只有获得真实结果后才能结束。"))
            } else {
                var completed: T? = null
                var terminated = false
                for (index in 0 until items.length()) {
                    val call = items.getJSONObject(index)
                    if (call.optString("type") != "function_call") continue
                    val id = call.getString("call_id")
                    val answered = (0 until history.length()).map { history.getJSONObject(it) }.firstOrNull {
                        it.optString("role") == "tool" && it.optString("callId") == id
                    }
                    if (answered != null) {
                        if (answered.optBoolean("terminal")) terminated = true
                        continue
                    }
                    if (terminated || completed != null) {
                        history.put(AgentTranscript.toolResult(id, call.getString("name"),
                            JSONObject().put("status", "cancelled").put("message", "任务已结束，此调用未执行")))
                        checkpoint(history)
                        continue
                    }
                    val args = runCatching { JSONObject(call.getString("arguments")) }.getOrElse {
                        JSONObject().put("_argumentError", "工具参数必须为合法 JSON 对象")
                    }
                    completed = step(args.put("tool", call.getString("name")).put("_callId", id).toString())
                }
                checkpoint(history)
                return completed
            }
            checkpoint(history)
            return null
        }
        val callId = response?.optString("_callId").orEmpty().ifBlank { java.util.UUID.randomUUID().toString() }

        val step = try {
            val command = JSONObject(raw)
            require(!command.has("_argumentError")) { command.getString("_argumentError") }
            execute(command)
        } catch (error: CancellationException) { throw error }
        catch (error: ModelCallException) { throw error }
        catch (error: java.io.IOException) { throw error }
        catch (error: ToolValidationException) { AgentStep<T>(JSONObject().put("error", error.toJson())) }
        catch (error: IllegalArgumentException) { AgentStep<T>(JSONObject().put("error", error.message)) }
        catch (error: IllegalStateException) { AgentStep<T>(JSONObject().put("error", error.message)) }
        catch (error: org.json.JSONException) { AgentStep<T>(JSONObject().put("error", "命令必须为合法 JSON，参数类型必须正确")) }
        catch (error: Exception) { AgentStep<T>(JSONObject().put("error", error.message ?: "工具执行失败")) }
        if (step.output.has("error")) onToolError()
        history.put(AgentTranscript.toolResult(callId, response?.optString("tool", "invalid") ?: "invalid", step.output)
            .put("terminal", step.completed != null))
        checkpoint(history)
        return step.completed
    }
    var completed: T? = null
    val journal = object : SessionJournal {
        override suspend fun context() = history
        override suspend fun pending(): ToolCall? {
            for (index in 0 until history.length()) {
                val event = history.getJSONObject(index)
                if (!event.has("pending_command")) continue
                val raw = event.getString("pending_command")
                val id = event.getString("pending_id")
                val answered = (index + 1 until history.length()).any {
                    val result = history.getJSONObject(it)
                    result.optString("role") == "tool" && result.optString("callId") == id
                }
                if (answered) {
                    event.remove("pending_command")
                    event.remove("pending_id")
                    continue
                }
                return ToolCall(id, "dispatch", JSONObject().put("raw", raw).put("index", index))
            }
            return null
        }
        override suspend fun accept(command: JSONObject): ToolCall {
            var raw = command.getString("raw")
            val parsed = runCatching { JSONObject(raw) }.getOrNull()
            val special = parsed?.optString("tool") in setOf("_response", "_parallel") && parsed?.has("_callId") == false
            val id = parsed?.optString("_callId").orEmpty().ifBlank { java.util.UUID.randomUUID().toString() }
            val event = if (special) JSONObject().put("role", "assistant").put("content", "")
                .put("responseItems", parsed!!.getJSONArray("_responseItems"))
            else {
                if (parsed != null) raw = parsed.put("_callId", id).toString()
                JSONObject().put("role", "assistant").put("callId", id).put("content", raw)
            }
            val index = history.length()
            history.put(event.put("pending_command", raw).put("pending_id", id))
            checkpoint(history)
            return ToolCall(id, "dispatch", JSONObject().put("raw", raw).put("index", index))
        }
        override suspend fun execute(call: ToolCall): RunState {
            completed = step(call.arguments.getString("raw"))
            history.getJSONObject(call.arguments.getInt("index")).apply {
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
        AgentLoop.create(journal, next = { JSONObject().put("raw", next(it)) }, shouldContinue = { maxSteps == null || it < maxSteps }).run()
    } catch (error: AgentTurnLimitException) {
        history.put(JSONObject().put("role", "system").put("content", error.message).put("run_state", RunState.FAILED.name))
        checkpoint(history)
        throw error
    }
    return completed ?: throw AgentPausedException()
}
