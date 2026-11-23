package com.locusable.admh.agent

import com.knuddels.jtokkit.Encodings
import com.knuddels.jtokkit.api.EncodingType
import com.knuddels.jtokkit.api.IntArrayList
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import org.json.JSONArray
import org.json.JSONObject

internal object ContextTokens {
    // Conservative local ceiling, not a claim about the selected provider/model's actual window.
    // Keep budgeting and compaction on this same ceiling until model capabilities are available.
    const val CONTEXT_WINDOW = 128_000
    const val CHAT_OUTPUT_TOKENS = 4096
    const val DEFAULT_TASK_OUTPUT_TOKENS = 8192
    const val COMPACTION_HEADROOM = 2048
    private val encoding by lazy { Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.O200K_BASE) }

    fun count(text: String): Int = encoding.countTokensOrdinary(text)

    fun request(body: JSONObject, serialized: String = body.toString()): Long =
        count(serialized) + (body.optJSONArray("input")?.length() ?: 0) * 8L

    fun inputBudget(body: JSONObject): Int =
        CONTEXT_WINDOW - body.optInt("max_output_tokens", DEFAULT_TASK_OUTPUT_TOKENS)

    fun exceedsBudget(body: JSONObject, serialized: String = body.toString()): Boolean =
        request(body, serialized) > inputBudget(body)

    fun input(events: JSONArray): Int {
        val input = AgentTranscript.modelInput(events)
        return count(input.toString()) + input.length() * 8
    }

    fun take(text: String, limit: Int): String = slice(text, limit, false)
    fun takeLast(text: String, limit: Int): String = slice(text, limit, true)

    private fun slice(text: String, limit: Int, fromEnd: Boolean): String {
        require(limit >= 0)
        val tokens = encoding.encodeOrdinary(text)
        if (tokens.size() <= limit) return text
        var size = limit
        while (size > 0) {
            val selected = IntArrayList(size)
            val start = if (fromEnd) tokens.size() - size else 0
            repeat(size) { selected.add(tokens.get(start + it)) }
            try {
                val result = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(encoding.decodeBytes(selected))).toString()
                if (count(result) <= limit) return result
            } catch (_: CharacterCodingException) {
            }
            size--
        }
        return ""
    }
}
