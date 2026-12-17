package com.locusable.admh.agent

import com.knuddels.jtokkit.Encodings
import com.knuddels.jtokkit.api.EncodingType
import org.json.JSONObject

internal object ContextTokens {
    // Local transport ceiling; individual models or compatible endpoints can have smaller windows.
    const val CONTEXT_WINDOW = 128_000
    const val DEFAULT_TASK_OUTPUT_TOKENS = 8192
    private val encoding by lazy { Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.O200K_BASE) }

    fun count(text: String): Int = encoding.countTokensOrdinary(text)

    fun request(body: JSONObject, serialized: String = body.toString()): Long =
        count(serialized) + (body.optJSONArray("input")?.length() ?: 0) * 8L

    fun inputBudget(body: JSONObject, window: Int = CONTEXT_WINDOW): Int =
        window - body.optInt("max_output_tokens", DEFAULT_TASK_OUTPUT_TOKENS)

    fun exceedsBudget(body: JSONObject, serialized: String = body.toString(), window: Int = CONTEXT_WINDOW): Boolean =
        request(body, serialized) > inputBudget(body, window)
}
