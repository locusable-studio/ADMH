package com.locusable.cuip.domain.memory

import com.locusable.cuip.domain.card.MeasurementEntry
import org.json.JSONObject

internal data class CardMemory(
    val id: String,
    val revision: Int,
    val text: String,
    val category: String,
    val createdAt: Long,
    val itemNames: List<String> = emptyList(),
    val ledgerPeople: List<String> = emptyList(),
    val ledgerItems: List<String> = emptyList(),
    val measurement: MeasurementEntry? = null,
    val textTruncated: Boolean = false,
) {
    fun toJson() = identityJson().put("text", text).put("textTruncated", textTruncated).apply { measurement?.let { put("measurementEntry", it.toJson()) } }

    fun identityJson() = JSONObject().put("id", id).put("category", category)
        .put("createdAt", createdAt)
        .put("itemNames", org.json.JSONArray(itemNames))
        .put("ledgerPeople", org.json.JSONArray(ledgerPeople)).put("ledgerItems", org.json.JSONArray(ledgerItems))
}

internal object MemoryReference {
    private val history = Regex("""上次|上回|上个月|去年|以前|之前|先前|那次|那天|当时|归档|历史记录|\b(?:last time|previously|last year|archived)\b""", RegexOption.IGNORE_CASE)
    private val reference = Regex("""那[个件家笔位本只张份条辆部台]|同一|老地方|它|他|她|\b(?:same|that|it|them)\b""", RegexOption.IGNORE_CASE)
    private val explicitLookup = Regex("""(?:上次|上回|先前|之前|以前)(?:记的|记录的)?\s*那[个件家笔位本只张份条辆部台]|\b(?:the same .+ as last time|that .+ from last time)\b""", RegexOption.IGNORE_CASE)
    fun mentionsHistory(text: String) = history.containsMatchIn(text)
    fun isReference(text: String) = mentionsHistory(text) || reference.containsMatchIn(text)
    fun requiresLookup(text: String) = explicitLookup.containsMatchIn(text)
}
