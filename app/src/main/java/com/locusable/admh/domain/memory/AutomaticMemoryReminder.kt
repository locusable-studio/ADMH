package com.locusable.admh.domain.memory

import org.json.JSONObject

internal object AutomaticMemoryReminder {
    fun apply(card: JSONObject, enabled: Boolean, now: Long) {
        if (!enabled || card.optString("category") != "todo") return
        if (card.optString("reminderState", "none") !in setOf("none", "needs_time")) return
        if (card.optLong("reminderAt") > 0) return
        val at = card.optLong("suggestedReminderAt")
        if (at <= now) return
        card.put("reminderAt", at).put("reminderState", "scheduled")
    }
}
