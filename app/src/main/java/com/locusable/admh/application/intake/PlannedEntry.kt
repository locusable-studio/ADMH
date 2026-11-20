package com.locusable.admh.application.intake


import com.locusable.admh.tools.ToolValidationException
import com.locusable.admh.application.agent.runResultTool
import org.json.JSONObject

internal enum class CardOperation(val value: String) {
    CREATE("create"), UPDATE("update"), COMPLETE("complete")
}

internal data class PlannedEntry(
    val sourceText: String,
    val operation: CardOperation,
    val intent: SaveIntent?,
    val memoryId: String,
    val reference: String,
    val draft: JSONObject?,
    val patch: JSONObject,
) {
    companion object {
        suspend fun decode(output: JSONObject, source: String): PlannedEntry {
            fun string(field: String, default: String? = null): String {
                val value = if (output.has(field)) output.get(field) else default
                return value as? String ?: throw ToolValidationException("resolve_intent", field, "字段必须为字符串")
            }
            fun optionalObject(field: String): JSONObject? = if (!output.has(field)) null else
                output.optJSONObject(field) ?: throw ToolValidationException("resolve_intent", field, "字段必须为对象")
            val operation = string("operation", "create")
            return PlannedEntry(
                SourceEvidence.text(output, source),
                CardOperation.entries.singleOrNull { it.value == operation }
                    ?: throw ToolValidationException("resolve_intent", "operation", "未知卡片操作"),
                optionalObject("intent")?.let { runResultTool(IntentTool, IntentInput(source, it)) },
                string("memoryId", ""), string("reference", "").trim(),
                optionalObject("draft"), optionalObject("patch") ?: JSONObject(),
            )
        }
    }
}
