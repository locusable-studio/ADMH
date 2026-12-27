package com.locusable.admh.ai

import com.locusable.admh.agent.ModelCallException
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction
import org.json.JSONObject

internal class StreamInterruptedException : ModelCallException("模型流式响应提前结束，请重试")

internal object ResponsesStream {
    fun read(input: InputStream, ensureActive: () -> Unit, onText: (String) -> Unit,
        onFailedResponse: (JSONObject?) -> Unit = {},
        onReasoning: ((JSONObject) -> Unit)? = null,
        onToolDelta: ((String, String) -> Unit)? = null): String {
        val bounded = object : FilterInputStream(input) {
            var remaining = 8 * 1024 * 1024

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                check(remaining > 0) { "流式响应过大" }
                return super.read(buffer, offset, minOf(length, remaining)).also { if (it > 0) remaining -= it }
            }
        }
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val reader = InputStreamReader(bounded, decoder).buffered()
        val tools = mutableMapOf<Int, String>()
        val data = StringBuilder()
        while (true) {
            ensureActive()
            val line = reader.readLine() ?: break
            if (line.startsWith("data:")) {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.removePrefix("data:").removePrefix(" "))
            }
            if (line.isNotEmpty() || data.isEmpty()) continue

            val payload = data.toString()
            data.clear()
            if (payload == "[DONE]") break
            val event = JSONObject(payload)
            ensureActive()
            when (event.optString("type")) {
                "response.output_item.added" -> {
                    val item = event.optJSONObject("item")
                    if (item?.optString("type") == "function_call") {
                        tools[event.optInt("output_index", 0)] = item.optString("name")
                    }
                }
                "response.function_call_arguments.delta" -> tools[event.optInt("output_index", 0)]?.let {
                    onToolDelta?.invoke(it, event.getString("delta"))
                }
                "response.output_text.delta" -> onText(event.getString("delta"))
                "response.reasoning_summary_text.delta", "response.reasoning_text.delta" ->
                    if (event.opt("delta") is String) onReasoning?.invoke(event)
                "response.completed" -> return event.getJSONObject("response").toString()
                "error", "response.failed", "response.incomplete" -> {
                    val response = event.optJSONObject("response")
                    if (event.optString("type") == "response.incomplete" && response != null &&
                        ResponsesOutput.reachedOutputLimit(response)) return response.toString()
                    onFailedResponse(response ?: event)
                    val code = response?.optJSONObject("error")?.optString("code")
                        ?: event.optString("code")
                    if (code == "context_length_exceeded") throw AiHttpException(400, "模型上下文超出限制", code)
                    error("模型流式响应未完成，请重试")
                }
            }
        }
        throw StreamInterruptedException()
    }
}
