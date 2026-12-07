package com.locusable.admh.agent

import org.json.JSONArray

internal class AgentTurnLimitException(limit: Int) : Exception("已达到 $limit 步上限，任务已结束")

internal class AgentRequestLimitException(limit: Int) : Exception("已达到每批 $limit 次模型请求上限")

internal class AgentPausedException : Exception("任务已暂停，将从保存的步骤继续")

internal enum class RunState { RUNNING, WAITING_USER, PAUSED, COMPLETED, CANCELLED, FAILED }

internal sealed interface AcceptedStep<out Pending> {
    data class Execute<Pending>(val call: Pending) : AcceptedStep<Pending>
    data class Ended(val state: RunState) : AcceptedStep<Nothing>
}

internal interface SessionJournal<Turn, Pending : Any> {
    suspend fun context(): JSONArray
    suspend fun pending(): Pending?
    suspend fun accept(turn: Turn): AcceptedStep<Pending>
    suspend fun execute(call: Pending): RunState
    suspend fun pause(reason: String)
}

internal interface Agent {
    suspend fun run(): RunState
}
