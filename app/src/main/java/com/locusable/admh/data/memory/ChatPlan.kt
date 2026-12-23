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

    // Only planned replies use the structured activity format. Old rows remain plain lines.
    fun encode(steps: List<String>): String = PREFIX + JSONObject()
        .put("question", questionId).put("tasks", JSONArray(tasks))
        .put("results", JSONArray(results.map { it.name })).put("review", review)
        .put("ai_summary", aiSummary).put("steps", JSONArray(steps)).toString()

    companion object {
        private const val PREFIX = "ADMH:chat-plan:1:"

        fun isSentence(text: String): Boolean {
            if (text.isBlank() || '\n' in text || '\r' in text) return false
            return BreakIterator.getSentenceInstance().run {
                setText(text)
                next() == text.length
            }
        }

        fun decode(raw: String): Pair<List<String>, ChatPlan?> {
            if (raw.startsWith(PREFIX)) {
                runCatching {
                    val json = JSONObject(raw.removePrefix(PREFIX))
                    fun strings(key: String) = json.getJSONArray(key).let { List(it.length(), it::getString) }
                    val plan = ChatPlan(json.getLong("question"), strings("tasks"),
                        strings("results").map(Result::valueOf), json.getBoolean("review"),
                        json.optString("ai_summary").ifBlank { null })
                    require(plan.questionId > 0 && plan.tasks.size >= 2 && plan.results.size <= plan.tasks.size)
                    return strings("steps") to plan
                }
            }
            return raw.lines().filter(String::isNotBlank) to null
        }
    }
}
