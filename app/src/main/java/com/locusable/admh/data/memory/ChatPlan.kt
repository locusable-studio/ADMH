package com.locusable.admh.data.memory

import org.json.JSONArray
import org.json.JSONObject
import java.text.BreakIterator

/** Display-only snapshot. Earlier replies keep their own text, links and activity. */
internal data class ChatPlan(
    val questionId: Long,
    val tasks: List<String>,
    val results: List<Result>,
    val review: Boolean = false,
    val aiSummary: String? = null,
) {
    enum class Result { DONE, FAILED, SKIPPED }

    val done get() = results.count { it == Result.DONE }
    val failed get() = results.count { it == Result.FAILED }
    val skipped get() = results.count { it == Result.SKIPPED }
    val finished get() = results.size == tasks.size
    val successful get() = done == tasks.size

    fun recorded(result: Result): ChatPlan {
        check(!finished)
        return copy(results = results + result, review = false)
    }

    companion object {
        fun isSentence(text: String): Boolean {
            if (text.isBlank() || '\n' in text || '\r' in text) return false
            return BreakIterator.getSentenceInstance().run {
                setText(text)
                next() == text.length
            }
        }
    }
}

/** Only a successful transaction can mark its final step as a committed action. */
internal data class ChatActivity(val steps: List<String>, val plan: ChatPlan?, val committed: Boolean = false) {
    fun encode(): String {
        if (plan == null && !committed) return steps.joinToString("\n") { it.replace('\n',' ') }
        val json = JSONObject().put("steps",JSONArray(steps)).put("committed",committed)
        if (plan != null) json.put("question",plan.questionId).put("tasks",JSONArray(plan.tasks))
            .put("results",JSONArray(plan.results.map { it.name })).put("review",plan.review)
            .put("ai_summary",plan.aiSummary)
        return PREFIX + json
    }

    companion object {
        private const val PREFIX = "ADMH:chat-plan:1:"

        fun decode(raw: String): ChatActivity {
            if (raw.startsWith(PREFIX)) {
                runCatching {
                    val json = JSONObject(raw.removePrefix(PREFIX))
                    fun strings(key: String) = json.getJSONArray(key).let { List(it.length(), it::getString) }
                    val plan = if (!json.has("question")) null else ChatPlan(json.getLong("question"), strings("tasks"),
                        strings("results").map(ChatPlan.Result::valueOf), json.getBoolean("review"),
                        json.optString("ai_summary").ifBlank { null })
                    if (plan != null) require(plan.questionId > 0 && plan.tasks.size >= 2 && plan.results.size <= plan.tasks.size)
                    return ChatActivity(strings("steps"),plan,json.optBoolean("committed"))
                }
            }
            return ChatActivity(raw.lines().filter(String::isNotBlank),null)
        }
    }
}
