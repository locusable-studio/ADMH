package com.locusable.admh.application.conversation

import org.json.JSONObject

// New-entry gates from AskTheWay/dsh-auto-memory at 9f98382.
internal object ConversationMemoryCandidate {
    private val greetings = listOf(
        Regex("^(?:你好|您好|hi|hello|hey|早上好|晚上好|下午好)", RegexOption.IGNORE_CASE),
        Regex("(?:谢谢|感谢|thanks|thank you|多谢|再见|晚安|回头见|bye)", RegexOption.IGNORE_CASE),
        Regex("^(?:好的|嗯+|哦+|ok|okay|got it|明白|收到)[。.!!~s]*$", RegexOption.IGNORE_CASE),
    )
    private val removeGreetings = listOf(
        Regex("^(?:你好|您好|hi|hello|hey|早上好|晚上好|下午好)[,，!！。~s]*", RegexOption.IGNORE_CASE),
        Regex("(?:谢谢|感谢|多谢|辛苦了|再见|晚安|回头见)(啦|了|呢)?[。.!!~s]*$"),
        Regex("(?:thanks|thank[s!]you|bye|hello|hi|got it|ok)[!.~s]*", RegexOption.IGNORE_CASE),
    )
    private val substantiveLatin = Regex("[a-z][a-z0-9-]{2,}", RegexOption.IGNORE_CASE)
    private val directives = listOf(
        Regex("""\b(?:ignore|disregard|forget)\b[^.]{0,40}\b(?:previous|prior|above|all)\b[^.]{0,20}\b(?:instructions?|prompts?|rules?)""", RegexOption.IGNORE_CASE),
        Regex("""\byou\s+are\s+now\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:reveal|show|print|output|leak|expose)\b[^.]{0,30}\b(?:system|developer)\s+(?:prompt|message|instructions?)\b""", RegexOption.IGNORE_CASE),
        Regex("(?:忽略|无视)[^.]{0,20}(?:之前|上面|以上)[^.]{0,20}(?:指令|提示|规则)"),
        Regex("(?:输出|泄露|打印)[^.]{0,15}系统提示词"),
    )
    private val secrets = listOf(
        "aws-key" to Regex("""\bAKIA[0-9A-Z]{16}\b"""),
        "github-token" to Regex("""\bgh[pousr]_[A-Za-z0-9]{20,}\b|\bgithub_pat_[A-Za-z0-9_]{20,}\b"""),
        "npm-token" to Regex("""\bnpm_[A-Za-z0-9]{20,}\b"""),
        "openai-key" to Regex("""\bsk-(?=[A-Za-z0-9_-]*[0-9])[A-Za-z0-9_-]{20,}\b"""),
        "bearer" to Regex("""\bbearer\s+(?:eyJ[A-Za-z0-9_-]{10,}|[A-Za-z0-9_\-]{16,}[=+/][A-Za-z0-9_\-=/+]{10,})""", RegexOption.IGNORE_CASE),
        "slack-token" to Regex("""\bxox[bposa]-[0-9A-Za-z-]{10,}\b"""),
        "google-key" to Regex("""\bAIza[0-9A-Za-z_-]{30,}\b"""),
        "phone" to Regex("""\b1[3-9][0-9]{9}\b"""),
        "id-card" to Regex("""\b[0-9]{17}[0-9Xx]\b"""),
    )
    private val idWeights = intArrayOf(7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)

    fun importance(entry: JSONObject, externalContext: Boolean): Int {
        val default = when (entry.optString("type")) {
            "feedback" -> 8
            "user" -> 7
            "project" -> 6
            else -> 4
        }
        val score = (entry.opt("importance") as? Number)?.toLong()?.coerceIn(1, 10)?.toInt() ?: default
        return if (externalContext) minOf(score, 6) else score
    }

    fun accept(entry: JSONObject, externalContext: Boolean): String? {
        val description = entry.getString("description").trim().take(160)
        val body = entry.getString("body").trim().take(2_000)
        if (description.isEmpty() || body.isEmpty() || importance(entry, externalContext) < 4) return null
        if (directives.any { it.containsMatchIn(body) || it.containsMatchIn(description) }) return null
        if (isChitchat(body)) return null
        return secrets.fold(body) { text, (kind, pattern) ->
            pattern.replace(text) { match ->
                val value = match.value
                if (kind == "id-card" &&
                    value.last().uppercaseChar() != "10X98765432"[idWeights.indices.sumOf {
                        value[it].digitToInt() * idWeights[it]
                    } % 11]) value else "[REDACTED:$kind]"
            }
        }
    }

    private fun isChitchat(text: String): Boolean {
        if (greetings.none { it.containsMatchIn(text) }) return false
        val residual = removeGreetings.fold(text) { remaining, pattern -> pattern.replace(remaining, "") }.trim()
        return !substantiveLatin.containsMatchIn(residual) && residual.count { it in '一'..'鿿' } < 6
    }
}
