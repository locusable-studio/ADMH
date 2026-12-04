package com.locusable.admh.domain.conversation

import org.json.JSONArray
import org.json.JSONObject

internal data class ConversationToolStep(
    val name: String,
    val detail: String,
    val status: String = "",
    val resultCount: Int? = null,
    val reasoningOffset: Int? = null,
    val callId: String = "",
) {
    fun json() = JSONObject().put("name", name).put("detail", detail).put("status", status)
        .put("resultCount", resultCount ?: JSONObject.NULL).put("reasoningOffset", reasoningOffset)
        .put("callId", callId.takeIf(String::isNotEmpty))

    companion object {
        fun fromJson(step: JSONObject) = ConversationToolStep(
            step.getString("name"), step.optString("detail"), step.optString("status"),
            step.optInt("resultCount", -1).takeIf { it >= 0 },
            step.optInt("reasoningOffset", -1).takeIf { it >= 0 }, step.optString("callId"),
        )

        fun read(steps: JSONArray?): List<ConversationToolStep> =
            if (steps == null) emptyList() else List(steps.length()) { fromJson(steps.getJSONObject(it)) }
    }
}
