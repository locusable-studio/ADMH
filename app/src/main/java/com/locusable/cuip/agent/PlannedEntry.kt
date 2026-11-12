package com.locusable.cuip.agent

import com.locusable.cuip.agent.skill.IntentInput
import com.locusable.cuip.agent.skill.ResolveIntentSkill
import com.locusable.cuip.agent.skill.SaveIntent
import com.locusable.cuip.agent.skill.SkillFailure
import com.locusable.cuip.agent.skill.runIntakeSkill
import org.json.JSONObject

internal enum class CardOperation(val value: String) {
    CREATE("create"), UPDATE("update"), COMPLETE("complete"), ARCHIVE("archive")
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
                return value as? String ?: throw SkillFailure("resolve_intent", field, "字段必须为字符串")
            }
            fun optionalObject(field: String): JSONObject? = if (!output.has(field)) null else
                output.optJSONObject(field) ?: throw SkillFailure("resolve_intent", field, "字段必须为对象")
            val operation = string("operation", "create")
            return PlannedEntry(
                SourceEvidence.text(output, source),
                CardOperation.entries.singleOrNull { it.value == operation }
                    ?: throw SkillFailure("resolve_intent", "operation", "未知卡片操作"),
                optionalObject("intent")?.let { runIntakeSkill(ResolveIntentSkill, IntentInput(source, it)) },
                string("memoryId", ""), string("reference", "").trim(),
                optionalObject("draft"), optionalObject("patch") ?: JSONObject(),
            )
        }
    }
}
