package com.locusable.admh.ai

import com.locusable.admh.agent.ModelCallException
import com.locusable.admh.agent.ContextTokens
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolSpec
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject

internal class AiHttpException(val status: Int, message: String, val code: String = "",
    val retryAfterMillis: Long = 0L) : ModelCallException(message)

internal fun retryAfterMillis(header: String?, now: Long = System.currentTimeMillis()): Long {
    val value = header?.trim() ?: return 0
    val seconds = value.toLongOrNull()
    if (seconds != null) return seconds.coerceIn(0,86400) * 1000
    return try {
        val at = java.time.ZonedDateTime.parse(value,java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
        (at.toInstant().toEpochMilli()-now).coerceIn(0,86_400_000)
    } catch (_: java.time.DateTimeException) { 0L }
}

internal class RequestContextLimitException(window: Int = ContextTokens.CONTEXT_WINDOW) :
    ModelCallException("请求超过本地上下文预算（$window tokens）")

internal class BackgroundNetwork(val connectivity: android.net.ConnectivityManager) :
    kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<BackgroundNetwork>
}

object ResponsesClient {
    private val connectionTest = ToolSpec("connection_test", JsonSchema.obj("ok" to JSONObject().put("type", "boolean")),
        "Start the connection test with ok=true to obtain a code.")
    private val confirmConnection = ToolSpec("confirm_connection", JsonSchema.obj("code" to JsonSchema.string()),
        "Finish the test by returning the code from connection_test.")

    internal fun testRequest(config: AiConfig): JSONObject = JSONObject()
        .put("_usage_purpose", "connection_test")
        .put("model", config.model.trim()).put("store", false)
        .put("input", JSONArray().put(JSONObject().put("role", "user")
            .put("content", "Call connection_test with ok=true, then pass its code to confirm_connection.")))
        .put("tools", JSONArray().put(connectionTest.responsesSchema()))
        .put("tool_choice", "required").put("parallel_tool_calls", false)
        .put("include", config.reasoningInclude())
        .put("max_output_tokens", ContextTokens.DEFAULT_TASK_OUTPUT_TOKENS)

    suspend fun testConnection(config: AiConfig,
        send: suspend (JSONObject, Boolean) -> String = { body, stream ->
            if (stream) requestToolStream(config,AiProfile.GENERAL,body) { _,_ -> }
            else request(config,AiProfile.GENERAL,body)
        }) {
        val probe = testRequest(config)
        val first = ResponsesOutput.readTurn(send(probe, false))
        val start = first.calls.single()
        check(start.name == connectionTest.name && start.arguments.opt("ok") == true) { "工具测试未成功" }

        val code = kotlin.random.Random.nextInt(100000, 1000000).toString()
        val replay = ResponsesCompatibility(config).replay(first.items)
        val next = JSONObject(probe.toString()).apply {
            put("tools", JSONArray().put(confirmConnection.responsesSchema()))
            val input = getJSONArray("input")
            for (i in 0 until replay.length()) input.put(replay.get(i))
            input.put(JSONObject().put("type", "function_call_output").put("call_id", start.id)
                .put("output", JSONObject().put("code", code).toString()))
        }
        val finish = ResponsesOutput.readTurn(send(next, true)).calls.single()
        check(finish.id != start.id && finish.name == confirmConnection.name && finish.arguments.opt("code") == code) {
            "工具结果回传测试未成功"
        }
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

    internal suspend fun requestToolStream(
        config: AiConfig, profile: AiProfile, request: JSONObject, onToolDelta: (String, String) -> Unit,
    ): String = coroutineScope { exchange(config, profile, request, onToolDelta = onToolDelta) }

    private suspend fun CoroutineScope.exchange(
        config: AiConfig, profile: AiProfile, request: JSONObject,
        onToolDelta: ((String, String) -> Unit)? = null,
    ): String = suspendCancellableCoroutine { continuation ->
        val streaming = onToolDelta != null
        val background = continuation.context[BackgroundNetwork]
        if (background != null && background.connectivity.activeNetwork == null) {
            throw java.net.UnknownHostException("设备离线")
        }
        config.validate(profile)
        val endpoint = config.endpoint(profile)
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
                connection.setRequestProperty("Authorization", "Bearer ${bearerToken(config.apiKey)}")
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("Accept", if (!streaming) "application/json" else "text/event-stream")
                val bytes = serializeRequest(request, streaming = streaming, window = ContextTokens.CONTEXT_WINDOW).toByteArray(Charsets.UTF_8)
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
                    }.getOrDefault("") else "",
                    retryAfterMillis(connection.getHeaderField("Retry-After"))
                )
                val result = connection.inputStream.use { input ->
                    if (streaming) {
                        val sse = connection.contentType?.substringBefore(';')?.trim()
                            .equals("text/event-stream", ignoreCase = true)
                        if (sse) return@use ResponsesStream.read(input, { continuation.context.ensureActive() }, {},
                            onFailedResponse = { response = it }, onToolDelta = onToolDelta)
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
                ResponseUsage.record(request, response)
                continuation.resumeWith(Result.success(result))
            } catch (error: Throwable) {
                if (error !is RequestContextLimitException) ResponseUsage.record(request, response, error)
                continuation.resumeWith(Result.failure(error))
            } finally { connection.disconnect() }
        }
    }
}
