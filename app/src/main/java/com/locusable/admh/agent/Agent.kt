package com.locusable.admh.agent

import com.locusable.admh.tools.ToolCall

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

internal class AgentTurnLimitException : Exception("已达到 50 轮上限，任务已结束")

internal class AgentPausedException : Exception("任务已暂停，将从保存的步骤继续")

internal enum class RunState { RUNNING, WAITING_USER, PAUSED, COMPLETED, CANCELLED, FAILED }

internal interface SessionJournal {
    suspend fun context(): JSONArray
    suspend fun pending(): ToolCall?
    suspend fun accept(command: JSONObject): ToolCall
    suspend fun execute(call: ToolCall): RunState
    suspend fun pause(reason: String)
}

internal interface Agent {
    suspend fun run(): RunState
}
