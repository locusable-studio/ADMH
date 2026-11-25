package com.locusable.admh.domain.card

import org.json.JSONObject

internal object TodoReminderActions {
    fun clear(note: JSONObject) {
        require(note.optString("category") == "todo") { "只有待办可以取消提醒" }
        require(note.optString("reminderState") !in setOf("done", "completed")) { "已完成的待办不能取消提醒" }
        note.put("reminderAt", 0).put("suggestedReminderAt", 0).put("reminderState", "none")
        note.remove("timeEvidence")
    }
}
