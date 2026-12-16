package com.locusable.admh.application.memory

/** Reads only the top-level answer string. The completed call still goes through tool validation. */
internal class JournalAnswerStream(private val preview: (String) -> Unit) {
    private val token = StringBuilder()
    private var depth = 0
    private var quoted = false
    private var escaped = false
    private var hexDigits = 0
    private var code = 0
    private var key = false
    private var answer = false
    private var done = false

    fun append(delta: String) {
        if (done) return
        val before = if (answer) token.length else 0
        for (c in delta) {
            if (!quoted) {
                when (c) {
                    '{', '[' -> { depth++; key = depth == 1 }
                    '}', ']' -> depth--
                    ',' -> if (depth == 1) { key = true; answer = false }
                    ':' -> key = false
                    '"' -> { quoted = true; token.clear() }
                }
            } else if (hexDigits > 0) {
                code = code * 16 + (c.digitToIntOrNull(16) ?: return stop())
                if (--hexDigits == 0) token.append(code.toChar())
            } else if (escaped) {
                escaped = false
                when (c) {
                    'u' -> { hexDigits = 4; code = 0 }
                    'n' -> token.append('\n')
                    'r' -> token.append('\r')
                    't' -> token.append('\t')
                    'b' -> token.append('\b')
                    'f' -> token.append('\u000c')
                    '"', '\\', '/' -> token.append(c)
                    else -> return stop()
                }
            } else when (c) {
                '\\' -> escaped = true
                '"' -> {
                    quoted = false
                    if (answer) { done = true; break }
                    answer = depth == 1 && key && token.toString() == "answer"
                    token.clear()
                }
                else -> token.append(c)
            }
        }
        if (answer && token.length > before && !token.last().isHighSurrogate()) preview(token.toString())
    }

    private fun stop() { done = true }
}
