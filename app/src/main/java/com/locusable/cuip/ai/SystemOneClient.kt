package com.locusable.cuip.ai

import org.json.JSONObject

object SystemOneClient {
    internal fun testRequest(config: AiConfig): JSONObject = JSONObject()
        .put("model", config.model.trim())
        .put("state", "connection test")
        .put("questions", JSONObject().put("ok", JSONObject()
            .put("type", "noul")
            .put("instructions", "Is this a connection test?")))

    internal fun validateResponse(body: String) {
        val answer = JSONObject(body).optJSONObject("answers")?.optJSONObject("ok")
        val value = answer?.opt("noul")
        check(value is Number && value.toDouble().isFinite() && value.toDouble() in 0.0..1.0) {
            "接口未返回有效的决策结果"
        }
    }

    suspend fun testConnection(config: AiConfig) =
        ResponsesClient.postTest(config, AiProfile.JEV, testRequest(config), ::validateResponse)
}
