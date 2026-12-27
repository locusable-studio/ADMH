package com.locusable.admh.application.agent

import com.locusable.admh.tools.ToolCall
import com.locusable.admh.tools.ToolDefinition
import com.locusable.admh.tools.ToolStep
import com.locusable.admh.tools.ToolValidationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import org.json.JSONObject

internal const val MAX_READS_PER_STEP = 4

private typealias Completion = suspend () -> JSONObject

internal inline fun <T> checkedTool(reject: (JSONObject) -> T, run: () -> T): T = try {
    run()
} catch (error: ToolValidationException) {
    reject(error.toJson())
} catch (error: IllegalArgumentException) {
    reject(JSONObject().put("error",error.message ?: "请检查参数"))
} catch (_: org.json.JSONException) {
    reject(JSONObject().put("error","请检查必填字段与参数类型"))
}

internal inline fun toolResult(run: () -> JSONObject) = checkedTool({ it },run)

internal fun checkReadIndex(index: Int) {
    require(index < MAX_READS_PER_STEP) { "本项超出同一步 $MAX_READS_PER_STEP 次查询上限，尚未执行。需要时下一步单独查询。" }
}

/** Admit against the same snapshot, overlap only independent loads, then publish in model order. */
internal suspend fun readBatch(
    calls: List<ToolCall>, step: ToolStep, tools: Map<String,ToolDefinition<JSONObject>>,
    scope: String, receipts: TaskReceipts,
): List<JSONObject> = supervisorScope {
    val pending = mutableSetOf<String>()
    val completions = calls.mapIndexed { index,call ->
        currentCoroutineContext().ensureActive()
        checkedTool<Completion>({ error -> { error } }) {
            checkReadIndex(index)
            step.admit(call)
            val key = receipts.key(call,scope)
            val work = if (receipts.needsLoad(call,key) && pending.add(key))
                tools.getValue(call.name).prepare(call.arguments) else null
            val loading = work?.let { async { it.load() } }
            suspend {
                receipts.read(call,scope) {
                    require(work != null && loading != null) { "本步相同查询未成功，请按前一项错误调整参数。" }
                    val value = loading.await()
                    currentCoroutineContext().ensureActive()
                    work.commit(value)
                    value
                }
            }
        }
    }
    completions.map { finish ->
        currentCoroutineContext().ensureActive()
        toolResult { finish() }
    }
}
