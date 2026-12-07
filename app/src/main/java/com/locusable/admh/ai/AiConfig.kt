package com.locusable.admh.ai

import com.locusable.admh.agent.ContextTokens
import java.net.URI

enum class AiProfile(val fileName: String, val title: String, val defaultUrl: String, val endpointPath: String) {
    GENERAL("ai-settings.enc", "通用模型", "https://api.openai.com/v1", "responses")
}

internal enum class AiProvider(val label: String, val baseUrl: String) {
    OPENAI("OpenAI", "https://api.openai.com/v1"),
    DEEPSEEK("DeepSeek", "https://api.deepseek.com");

    companion object {
        fun from(config: AiConfig): AiProvider? {
            val endpoint = runCatching { config.endpoint() }.getOrNull() ?: return null
            return entries.firstOrNull { endpoint == AiConfig(it.baseUrl).endpoint() }
        }
    }
}

class AiConfig(val baseUrl: String = "https://api.openai.com/v1", val apiKey: String = "", val model: String = "", val verified: Boolean = false) {
    fun endpoint(profile: AiProfile = AiProfile.GENERAL): String {
        val uri = try { URI(baseUrl.trim()) } catch (_: Exception) { throw IllegalArgumentException("服务地址格式不正确") }
        require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.query == null && uri.fragment == null) { "请输入不含账号、查询参数的 HTTPS 服务地址" }
        val base = baseUrl.trim().trimEnd('/')
        return when {
            uri.path.trimEnd('/').endsWith("/${profile.endpointPath}") -> base
            uri.host.equals("api.deepseek.com", ignoreCase = true) && uri.path.trimEnd('/').isEmpty() -> "$base/${profile.endpointPath}"
            uri.path.isNullOrBlank() || uri.path == "/" -> "$base/v1/${profile.endpointPath}"
            else -> "$base/${profile.endpointPath}"
        }
    }
    internal fun chatContextWindow(): Int = if (AiProvider.from(this) == AiProvider.OPENAI && model.trim() in setOf(
            "gpt-4o", "gpt-4.1", "gpt-4.1-mini", "gpt-5", "gpt-5-mini", "gpt-5.4", "gpt-5.4-mini", "gpt-5.5",
        )) ContextTokens.CONTEXT_WINDOW else 32_000

    fun validate(profile: AiProfile = AiProfile.GENERAL) {
        endpoint(profile)
        require(apiKey.isNotBlank() && apiKey.none { it == '\r' || it == '\n' }) { "请填写有效的 API 密钥" }
        require(model.isNotBlank()) { "请填写模型名称" }
    }
}
