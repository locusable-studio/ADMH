package com.locusable.cuip.domain.conversation

import org.json.JSONArray
import org.json.JSONObject

internal class ConversationLimitReached : IllegalStateException("本次会话已达10轮，请开启新会话")

internal object ConversationLimit {
    const val MAX_TURNS = 10

    fun userTurns(history: JSONArray?): Int = if (history == null) 0 else
        (0 until history.length()).count { history.getJSONObject(it).optString("role") == "user" }

    fun turns(record: JSONObject): Int = userTurns(record.optJSONArray("conversationHistory")) +
        (record.optJSONArray("conversationTurns")?.length() ?: 1)

    fun requireRoom(turns: Int) {
        if (turns >= MAX_TURNS) throw ConversationLimitReached()
    }
}
