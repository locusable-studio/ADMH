package com.locusable.admh.agent

import org.json.JSONArray

internal class AgentTurnLimitException : Exception("已达到 50 轮上限，任务已结束")

internal class AgentPausedException : Exception("任务已暂停，将从保存的步骤继续")

internal enum class RunState { RUNNING, WAITING_USER, PAUSED, COMPLETED, CANCELLED, FAILED }

internal interface SessionJournal<Turn, Pending : Any> {
    suspend fun context(): JSONArray
    suspend fun pending(): Pending?
    suspend fun accept(turn: Turn): Pending
    suspend fun execute(call: Pending): RunState
    suspend fun pause(reason: String)
}

internal interface Agent {
    suspend fun run(): RunState
}
