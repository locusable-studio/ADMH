package com.locusable.cuip.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

internal class AiHttpException(val status: Int, message: String) : IllegalStateException(message)

object ResponsesClient {
    internal fun testRequest(config: AiConfig): JSONObject = JSONObject()
        .put("model", config.model.trim()).put("store", false)
        .put("input", "Reply with exactly OK. This is a connection test.")
        .put("max_output_tokens", 512)

    internal fun validateResponse(body: String) {
        val response = JSONObject(body)
        check(response.optString("status") == "completed") { "接口已响应，但测试输出未完成" }
        val output = response.optJSONArray("output") ?: error("接口响应缺少 output")
        var hasText = false
        for (i in 0 until output.length()) {
            val item = output.getJSONObject(i)
            if (item.optString("type") != "message") continue
            val content = item.optJSONArray("content") ?: continue
            for (j in 0 until content.length()) {
                val part = content.getJSONObject(j)
                check(part.optString("type") != "refusal") { "接口已连接，但模型拒绝测试请求" }
                if (part.optString("type") == "output_text" && part.optString("text").isNotBlank()) hasText = true
            }
        }
        check(hasText) { "接口未返回 Responses 文本输出" }
    }

    suspend fun testConnection(config: AiConfig) = postTest(config, AiProfile.GENERAL, testRequest(config), ::validateResponse)

    internal suspend fun postTest(config: AiConfig, profile: AiProfile, request: JSONObject, validate: (String) -> Unit) {
        validate(request(config, profile, request))
    }

    internal suspend fun request(config: AiConfig, profile: AiProfile, request: JSONObject): String = withContext(Dispatchers.IO) {
        config.validate(profile)
        val connection = URL(config.endpoint(profile)).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 45_000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer ${config.apiKey.trim()}")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json")
            val bytes = request.toString().toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            coroutineContext.ensureActive()
            val status = connection.responseCode
            if (status !in 200..299) throw AiHttpException(status,
                when (status) {
                    401, 403 -> "鉴权失败，请检查 API 密钥 和模型权限"
                    404 -> "接口不存在，请检查 服务地址 和模型名称"
                    429 -> "请求受限，请检查额度或稍后重试"
                    in 300..399 -> "接口发生重定向，请直接填写目标 服务地址"
                    else -> "请求失败（HTTP $status），请确认服务支持 ${profile.endpointPath} 接口"
                }
            )
            val body = connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    coroutineContext.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(output.size() + count <= 1_048_576) { "接口响应过大" }
                    output.write(buffer, 0, count)
                }
                output.toString("UTF-8")
            }
            body
        } finally { connection.disconnect() }
    }

    fun userMessage(error: Exception): String = when (error) {
        is java.net.SocketTimeoutException -> "连接超时，请稍后重试"
        is java.io.IOException -> "网络连接失败，请检查服务地址和网络"
        is IllegalStateException, is IllegalArgumentException -> error.message ?: "AI 配置或响应异常"
        else -> "响应格式异常，请确认服务支持所选接口"
    }
}
