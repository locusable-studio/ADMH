package com.locusable.admh.ai

import android.content.Context
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.TokenUsageStore
import java.io.File
import org.json.JSONObject

internal object ResponseUsage {
    private const val MAX_BYTES = 512 * 1024L
    private val safeCode = Regex("[A-Za-z0-9_.:-]{1,100}")
    @Volatile private var context: Context? = null

    fun initialize(context: Context) {
        this.context = context.applicationContext
    }

    fun record(request: JSONObject, response: JSONObject?, error: Throwable? = null) {
        val app = context ?: return
        val entry = entry(request, response, error)
        val diagnostics = runCatching { if (AppStorage.available()) AppStorage.directory(app, "diagnostics") else null }.getOrNull()
        runCatching { TokenUsageStore.record(app, entry, diagnostics) }
        runCatching {
            append(diagnostics ?: app.noBackupFilesDir, entry)
        }
    }

    internal fun entry(request: JSONObject, response: JSONObject?, error: Throwable? = null): JSONObject {
        val usage = response?.optJSONObject("usage")
        val http = error as? AiHttpException
        val status = response?.optString("status")?.takeIf(safeCode::matches)
            ?: if (error == null) "unknown" else "failed"
        val reason = response?.optJSONObject("incomplete_details")?.optString("reason")?.takeIf(safeCode::matches)
            ?: response?.optJSONObject("error")?.optString("code")?.takeIf(safeCode::matches)
            ?: http?.code?.takeIf(safeCode::matches)
            ?: error?.javaClass?.simpleName
        fun tokens(value: JSONObject?, key: String) = if (value?.opt(key) is Number) value.optLong(key) else JSONObject.NULL
        return JSONObject().put("at", System.currentTimeMillis()).put("purpose", request.optString("_usage_purpose", "other"))
            .put("model", request.optString("model").takeIf(safeCode::matches) ?: JSONObject.NULL)
            .put("status", status).put("reason", reason ?: JSONObject.NULL).put("httpStatus", http?.status ?: JSONObject.NULL)
            .put("inputTokens", tokens(usage, "input_tokens")).put("outputTokens", tokens(usage, "output_tokens"))
            .put("totalTokens", tokens(usage, "total_tokens"))
            .put("cachedInputTokens", tokens(usage?.optJSONObject("input_tokens_details"), "cached_tokens"))
            .put("reasoningTokens", tokens(usage?.optJSONObject("output_tokens_details"), "reasoning_tokens"))
    }

    @Synchronized
    private fun append(directory: File, entry: JSONObject) {
        val file = File(directory, "response-usage.jsonl")
        val line = entry.toString() + "\n"
        if (file.length() + line.toByteArray(Charsets.UTF_8).size > MAX_BYTES) {
            val previous = File(directory, "response-usage.previous.jsonl")
            if (previous.exists() && !previous.delete()) return
            if (!file.renameTo(previous)) return
        }
        file.appendText(line, Charsets.UTF_8)
    }
}
