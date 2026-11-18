package com.locusable.admh.domain.memory

import com.locusable.admh.tools.canonicalJson
import org.json.JSONArray
import org.json.JSONObject

internal object MemoryCardUpdate {
    fun merge(previous: JSONObject, draft: JSONObject): JSONObject {
        require(canonicalJson(previous) == draft.getString("_expected")) { "卡片已变更，请重新提取" }
        require(previous.getString("category") == draft.getString("category"))
        val merged = JSONObject(previous.toString())
        val fields = listOf("title", "text", "noteText", "reminderText", "items", "ledgerEntry", "measurementEntry", "timeEvidence")
        fields.filter(draft::has).forEach { merged.put(it, draft.get(it)) }
        if (draft.has("suggestedReminderAt")) merged.put("suggestedReminderAt", draft.getLong("suggestedReminderAt"))
        fun sources(root: JSONObject): List<String> = root.optJSONArray("memorySources")?.let { values ->
            (0 until values.length()).map(values::getString)
        }.orEmpty()
        return merged.put("memorySources", JSONArray((sources(previous) + sources(draft)).distinct()))
            .put("revision", previous.optInt("revision") + 1)
    }
}
