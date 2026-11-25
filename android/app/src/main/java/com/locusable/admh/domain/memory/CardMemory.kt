package com.locusable.admh.domain.memory

import com.locusable.admh.domain.card.MeasurementEntry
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
    val reminderAt: Long? = null,
    val reminderState: String = "none",
    val reminderText: String = "",
    val ledger: com.locusable.admh.domain.card.LedgerEntry? = null,
    val zoneId: String = java.time.ZoneId.systemDefault().id,
) {
    fun toJson() = identityJson().put("revision", revision).put("text", text).put("textTruncated", textTruncated).apply { measurement?.let { put("measurementEntry", it.toJson()) } }

    fun identityJson() = JSONObject().put("id", id).put("category", category)
        .put("createdAt", createdAt)
        .put("itemNames", org.json.JSONArray(itemNames))
        .put("ledgerPeople", org.json.JSONArray(ledgerPeople)).put("ledgerItems", org.json.JSONArray(ledgerItems))
        .apply {
            ledger?.let { put("ledgerEntry", it.toJson()) }
            if (category == "todo") put("reminder", JSONObject().put("content", reminderText)
                .put("state", reminderState).put("zoneId", zoneId)
                .put("due_at", reminderAt?.let { java.time.Instant.ofEpochMilli(it)
                    .atZone(java.time.ZoneId.of(zoneId)).toOffsetDateTime().toString() } ?: JSONObject.NULL))
        }
companion object {
    fun fromJson(value: JSONObject): CardMemory {
        fun strings(key: String): List<String> = value.optJSONArray(key)?.let { array ->
            (0 until array.length()).map { array.getString(it) }
        }.orEmpty()
        val reminder = value.optJSONObject("reminder")
        return CardMemory(value.getString("id"), value.getInt("revision"), value.getString("text"),
            value.getString("category"), value.getLong("createdAt"), strings("itemNames"),
            strings("ledgerPeople"), strings("ledgerItems"),
            value.optJSONObject("measurementEntry")?.let(MeasurementEntry::fromJson),
            value.optBoolean("textTruncated"),
            reminder?.optString("due_at")?.takeIf { it.isNotBlank() && it != "null" }
                ?.let { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() },
            reminder?.optString("state") ?: "none", reminder?.optString("content").orEmpty(),
            value.optJSONObject("ledgerEntry")?.let(com.locusable.admh.domain.card.LedgerEntry::fromJson),
            reminder?.optString("zoneId") ?: java.time.ZoneId.systemDefault().id)
    }
}

}
