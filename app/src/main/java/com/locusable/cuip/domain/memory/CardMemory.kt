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
