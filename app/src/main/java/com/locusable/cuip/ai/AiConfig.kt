package com.locusable.cuip.ai

import java.net.URI

enum class AiProfile(val fileName: String, val title: String, val defaultUrl: String, val endpointPath: String) {
    GENERAL("ai-settings.enc", "通用模型", "https://api.openai.com/v1", "responses"),
    JEV("jev-settings.enc", "决策模型", "https://api.typesafe.ai/v1", "systemone")
}

class AiConfig(val baseUrl: String = "https://api.openai.com/v1", val apiKey: String = "", val model: String = "", val verified: Boolean = false, val thinkingEnabled: Boolean = false) {
    val supportsThinking: Boolean
        get() = runCatching {
            val uri = URI(baseUrl.trim())
            uri.scheme.equals("https", true) && uri.userInfo == null &&
                uri.host?.lowercase() in setOf("api.deepseek.com", "api.openai.com")
        }.getOrDefault(false)

    fun endpoint(profile: AiProfile = AiProfile.GENERAL): String {
        val uri = try { URI(baseUrl.trim()) } catch (_: Exception) { throw IllegalArgumentException("服务地址格式不正确") }
        require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.query == null && uri.fragment == null) { "请输入不含账号、查询参数的 HTTPS 服务地址" }
        val base = baseUrl.trim().trimEnd('/')
        return when {
            uri.path.trimEnd('/').endsWith("/${profile.endpointPath}") -> base
            uri.path.isNullOrBlank() || uri.path == "/" -> "$base/v1/${profile.endpointPath}"
            else -> "$base/${profile.endpointPath}"
        }
    }
    fun validate(profile: AiProfile = AiProfile.GENERAL) {
        endpoint(profile)
        require(apiKey.isNotBlank() && apiKey.none { it == '\r' || it == '\n' }) { "请填写有效的 API 密钥" }
        require(model.isNotBlank()) { "请填写模型名称" }
    }
}
