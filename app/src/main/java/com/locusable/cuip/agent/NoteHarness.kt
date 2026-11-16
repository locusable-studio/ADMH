package com.locusable.cuip.agent

import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

internal enum class RunState { RUNNING, WAITING_USER, PAUSED, COMPLETED, CANCELLED }

internal data class HarnessCall(val id: String, val name: String, val arguments: JSONObject) {
    fun toJson() = JSONObject().put("id", id).put("name", name).put("arguments", arguments)
    companion object {
        fun fromJson(value: JSONObject) = HarnessCall(value.getString("id"), value.getString("name"), value.getJSONObject("arguments"))
    }
}

/** Responses are journaled before execution; tools journal their result atomically with their writes. */
internal interface HarnessJournal {
    suspend fun context(): JSONArray
    suspend fun pending(): HarnessCall?
    suspend fun accept(command: JSONObject): HarnessCall
    suspend fun execute(call: HarnessCall): RunState
    suspend fun pause(reason: String)
}

internal class NoteHarness(
    private val journal: HarnessJournal,
    private val next: suspend (JSONArray) -> JSONObject,
    private val stepsPerSlice: Int = 32,
) {
    suspend fun run(): RunState {
        require(stepsPerSlice > 0)
        repeat(stepsPerSlice) {
            val call = journal.pending() ?: journal.accept(next(journal.context()))
            val state = journal.execute(call)
            if (state != RunState.RUNNING) return state
        }
        journal.pause("本次处理已暂停，已完成的修改已保存。可以继续，也可以补充或取消任务。")
        return RunState.PAUSED
    }
}

internal fun canonicalJson(value: Any?): String = when (value) {
    is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") { JSONObject.quote(it) + ":" + canonicalJson(value.get(it)) }
    is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonicalJson(value.get(it)) }
    is String -> JSONObject.quote(value)
    else -> value?.toString() ?: "null"
}

internal fun toolFailure(error: Exception): JSONObject {
    if (error is CancellationException) throw error
    return JSONObject().put("status", "error").put("message", error.message ?: "工具执行失败")
        .put("instruction", "读取当前状态并修复参数；不要重复已成功的操作，也不要把工具错误当作缺少用户事实。")
}
