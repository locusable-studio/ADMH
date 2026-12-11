package com.locusable.admh.ai

import com.locusable.admh.agent.ContextTokens
import java.net.URI

enum class AiProfile(val fileName: String, val title: String, val defaultUrl: String, val endpointPath: String) {
    GENERAL("ai-settings.enc", "通用模型", "https://api.openai.com/v1", "responses")
}

internal enum class AiProvider(val label: String?, val baseUrl: String) {
    OPENAI("OpenAI", AiProfile.GENERAL.defaultUrl),
    DEEPSEEK("DeepSeek", "https://api.deepseek.com"),
    CUSTOM(null, "");

    companion object {
        fun fromBaseUrl(baseUrl: String): AiProvider {
            val path = AiProfile.GENERAL.endpointPath
            val endpoint = runCatching { resolveEndpoint(baseUrl, path) }.getOrNull() ?: return CUSTOM
            return entries.firstOrNull { it != CUSTOM && endpoint == resolveEndpoint(it.baseUrl, path) } ?: CUSTOM
        }
    }
}

class AiConfig internal constructor(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val verified: Boolean,
    internal val provider: AiProvider,
    internal val credentialScope: String = "",
) {
    constructor(baseUrl: String = AiProfile.GENERAL.defaultUrl, apiKey: String = "", model: String = "", verified: Boolean = false) :
        this(baseUrl, apiKey, model, verified, AiProvider.fromBaseUrl(baseUrl))

    fun endpoint(profile: AiProfile = AiProfile.GENERAL): String = resolveEndpoint(baseUrl, profile.endpointPath)

    internal fun chatContextWindow(): Int = if (AiProvider.fromBaseUrl(baseUrl) == AiProvider.OPENAI && model.trim() in setOf(
            "gpt-4o", "gpt-4.1", "gpt-4.1-mini", "gpt-5", "gpt-5-mini", "gpt-5.4", "gpt-5.4-mini", "gpt-5.5",
        )) ContextTokens.CONTEXT_WINDOW else 32_000

    fun validate(profile: AiProfile = AiProfile.GENERAL) {
        endpoint(profile)
        require(apiKey.isNotBlank() && apiKey.none { it == '\r' || it == '\n' }) { "请填写有效的 API 密钥" }
        require(model.isNotBlank()) { "请填写模型名称" }
    }
}

private fun serviceUri(baseUrl: String): URI {
    val uri = try { URI(baseUrl.trim()) } catch (_: java.net.URISyntaxException) { throw IllegalArgumentException("服务地址格式不正确") }
    require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.query == null && uri.fragment == null) { "请输入不含账号、查询参数的 HTTPS 服务地址" }
    return uri
}

internal fun sameServiceOrigin(before: String, after: String): Boolean {
    fun origin(url: String) = serviceUri(url).let { it.host.lowercase() to if (it.port == -1) 443 else it.port }
    return runCatching { origin(before) == origin(after) }.getOrDefault(false)
}

private fun resolveEndpoint(baseUrl: String, endpointPath: String): String {
    val uri = serviceUri(baseUrl)
    val base = baseUrl.trim().trimEnd('/')
    val path = uri.path.orEmpty().trimEnd('/')
    return when {
        path.endsWith("/$endpointPath") -> base
        path.isEmpty() && !uri.host.equals("api.deepseek.com", ignoreCase = true) -> "$base/v1/$endpointPath"
        else -> "$base/$endpointPath"
    }
}
