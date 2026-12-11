package com.locusable.admh.ai

import com.locusable.admh.agent.ModelCallException
import com.locusable.admh.agent.ContextTokens
import com.locusable.admh.tools.JsonSchema
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject

internal class AiHttpException(val status: Int, message: String, val code: String = "") : ModelCallException(message)

internal class RequestContextLimitException(window: Int = ContextTokens.CONTEXT_WINDOW) :
    ModelCallException("请求超过本地上下文预算（$window tokens）")

internal class BackgroundNetwork(val connectivity: android.net.ConnectivityManager) :
    kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<BackgroundNetwork>
}

internal class AiTransportException(cause: java.io.IOException, val endpoint: String, val started: Long) :
    java.io.IOException(cause.message, cause)

object ResponsesClient {
    private val successfulRequest = kotlinx.coroutines.flow.MutableStateFlow<Pair<String, Long>?>(null)

    internal suspend fun awaitRecovery(error: AiTransportException) {
        kotlinx.coroutines.withTimeoutOrNull(60_000L) {
            successfulRequest.first { it != null && it.first == error.endpoint && it.second >= error.started }
        }
    }

    internal fun testRequest(config: AiConfig): JSONObject = JSONObject()
        .put("_usage_purpose", "connection_test")
        .put("model", config.model.trim()).put("store", false)
        .put("input", JSONArray().put(JSONObject().put("role", "user")
            .put("content", "Call connection_test with ok=true. After receiving its result, reply with a short confirmation.")))
        .put("tools", JSONArray().put(JSONObject().put("type", "function").put("name", "connection_test")
            .put("parameters", JsonSchema.obj("ok" to JSONObject().put("type", "boolean")))
            .put("strict", false)))
        .put("tool_choice", "required").put("parallel_tool_calls", false)
        .put("max_output_tokens", 8192)

    private fun validatedTestCall(body: String): JSONObject {
        val response = JSONObject(body)
        check(response.optString("status") == "completed") { "接口已响应，但测试输出未完成" }
        val output = response.optJSONArray("output") ?: error("接口响应缺少 output")
        val calls = (0 until output.length()).map { output.getJSONObject(it) }
            .filter { it.optString("type") == "function_call" }
        check(calls.size == 1) { "服务必须支持 Responses 原生工具调用" }
        val call = calls.single()
        check(call.optString("name") == "connection_test" && call.optString("call_id").isNotBlank()) { "工具调用格式不正确" }
        check(JSONObject(call.getString("arguments")).opt("ok") == true) { "工具测试未成功" }
        return call
    }

    internal fun testContinuation(request: JSONObject, body: String): JSONObject {
        val call = validatedTestCall(body)
        val callId = call.getString("call_id")
        return JSONObject(request.toString()).put("tool_choice", "none").apply {
            getJSONArray("input").put(call)
                .put(JSONObject().put("type", "function_call_output").put("call_id", callId).put("output", "{\"ok\":true}"))
        }
    }

    suspend fun testConnection(config: AiConfig) {
        val probe = testRequest(config)
        val response = request(config, AiProfile.GENERAL, probe)
        if (config.provider != AiProvider.CUSTOM) {
            validatedTestCall(response)
            return
        }
        var sawText = false
        val completed = requestStreaming(config, AiProfile.GENERAL, testContinuation(probe, response), onReasoning = null) {
            if (it.isNotBlank()) sawText = true
        }
        check(sawText) { "服务未返回流式文本" }
        ResponsesOutput.outputText(completed)
    }

    internal fun serializeRequest(request: JSONObject, streaming: Boolean, window: Int): String {
        val body = JSONObject(request.toString()).apply {
            remove("_usage_purpose")
            if (streaming) put("stream", true)
        }
        return body.toString().also { serialized ->
            if (ContextTokens.exceedsBudget(body, serialized, window)) throw RequestContextLimitException(window)
        }
    }

    internal suspend fun request(config: AiConfig, profile: AiProfile, request: JSONObject): String =
        coroutineScope { exchange(config, profile, request) }

    internal suspend fun requestChat(config: AiConfig, profile: AiProfile, request: JSONObject): String =
        coroutineScope { exchange(config, profile, request, window = ContextTokens.CHAT_CONTEXT_WINDOW) }

    internal suspend fun requestStreaming(
        config: AiConfig, profile: AiProfile, request: JSONObject,
        onReasoning: ((JSONObject) -> Unit)?, window: Int = ContextTokens.CONTEXT_WINDOW, onText: (String) -> Unit,
    ): String = coroutineScope { exchange(config, profile, request, onText, onReasoning, window) }

    private suspend fun CoroutineScope.exchange(
        config: AiConfig, profile: AiProfile, request: JSONObject, onText: ((String) -> Unit)? = null,
        onReasoning: ((JSONObject) -> Unit)? = null, window: Int = ContextTokens.CONTEXT_WINDOW,
    ): String = suspendCancellableCoroutine { continuation ->
        val background = continuation.context[BackgroundNetwork]
        if (background != null && background.connectivity.activeNetwork == null) {
            throw java.net.UnknownHostException("设备离线")
        }
        config.validate(profile)
        val endpoint = config.endpoint(profile)
        val started = android.os.SystemClock.elapsedRealtimeNanos()
        val connection = URL(endpoint).openConnection() as HttpURLConnection
        continuation.invokeOnCancellation {
            Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext, Runnable { connection.disconnect() })
        }
        launch(Dispatchers.IO) {
            var response: JSONObject? = null
            try {
                continuation.context.ensureActive()
                connection.requestMethod = "POST"
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 90_000
                connection.doOutput = true
                connection.setRequestProperty("Authorization", "Bearer ${config.apiKey.trim()}")
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("Accept", if (onText == null) "application/json" else "text/event-stream")
                val bytes = serializeRequest(request, streaming = onText != null, window = window).toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
                continuation.context.ensureActive()
                val status = connection.responseCode
                if (status !in 200..299) throw AiHttpException(status,
                    when (status) {
                        401, 403 -> "鉴权失败，请检查 API 密钥和模型权限"
                        404 -> "接口不存在，请检查服务地址和模型名称"
                        429 -> "请求受限，请检查额度或稍后重试"
                        in 300..399 -> "接口发生重定向，请直接填写目标服务地址"
                        else -> "请求失败（HTTP $status），请确认服务支持 ${profile.endpointPath} 接口"
                    }, if (status == 400) runCatching {
                        connection.errorStream?.use { stream ->
                            val reader = stream.reader(Charsets.UTF_8)
                            val chars = CharArray(8192)
                            var size = 0
                            while (size < chars.size) {
                                val count = reader.read(chars, size, chars.size - size)
                                if (count <= 0) break
                                size += count
                            }
                            JSONObject(String(chars, 0, size)).optJSONObject("error")?.optString("code")
                        }.orEmpty()
                    }.getOrDefault("") else ""
                )
                val result = connection.inputStream.use { input ->
                    if (onText != null) {
                        check(connection.contentType?.substringBefore(';')?.trim()
                            .equals("text/event-stream", ignoreCase = true)) { "服务未返回流式响应" }
                        return@use ResponsesStream.read(input, { continuation.context.ensureActive() }, onText,
                            onFailedResponse = { response = it }, onReasoning = onReasoning)
                    }
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        continuation.context.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        check(output.size() + count <= 1_048_576) { "接口响应过大" }
                        output.write(buffer, 0, count)
                    }
                    Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                        .decode(java.nio.ByteBuffer.wrap(output.toByteArray())).toString()
                }
                response = runCatching { JSONObject(result) }.getOrNull()
                val failureCode = response?.optJSONObject("error")?.optString("code")
                if (failureCode == "context_length_exceeded") throw AiHttpException(400, "模型上下文超出限制", failureCode)
                successfulRequest.value = endpoint to android.os.SystemClock.elapsedRealtimeNanos()
                ResponseUsage.record(request, response)
                continuation.resumeWith(Result.success(result))
            } catch (error: Throwable) {
                if (error !is RequestContextLimitException) ResponseUsage.record(request, response, error)
                val failure = if (error is java.io.IOException && continuation.context[BackgroundNetwork] != null) {
                    AiTransportException(error, endpoint, started)
                } else error
                continuation.resumeWith(Result.failure(failure))
            } finally { connection.disconnect() }
        }
    }

    fun userMessage(error: Exception): String = when (error) {
        is RequestContextLimitException, is com.locusable.admh.agent.AgentRequestLimitException -> error.message.orEmpty()
        is java.net.SocketTimeoutException -> "连接超时，请稍后重试"
        is java.io.IOException -> "网络连接失败，请检查服务地址和网络"
        is IllegalStateException, is IllegalArgumentException -> error.message ?: "AI 配置或响应异常"
        else -> "响应格式异常，请确认服务支持所选接口"
    }
}
