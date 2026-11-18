package com.locusable.admh.capture

import com.locusable.admh.domain.memory.AutomaticMemoryReminder
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AutomaticMemoryReminderTest {
    private fun card() = JSONObject().put("category", "todo").put("reminderState", "none")
        .put("reminderAt", 0).put("suggestedReminderAt", 2000)

    @Test fun enabledSchedulesFutureSuggestion() {
        val card = card()
        AutomaticMemoryReminder.apply(card, true, 1000)
        assertEquals(2000L, card.getLong("reminderAt"))
        assertEquals("scheduled", card.getString("reminderState"))
    }

    @Test fun disabledMissingAndPastTimesDoNotSchedule() {
        listOf(card() to false, card().put("suggestedReminderAt", 0) to true,
            card().put("suggestedReminderAt", 1000) to true,
            card().put("category", "note") to true).forEach { (card, enabled) ->
            AutomaticMemoryReminder.apply(card, enabled, 1000)
            assertEquals(0L, card.getLong("reminderAt"))
            assertEquals("none", card.getString("reminderState"))
        }
    }

    @Test fun existingAndFinishedRemindersArePreserved() {
        listOf("scheduled", "delivered", "done", "completed", "cancelled").forEach { state ->
            val card = card().put("reminderState", state).put("reminderAt", 1500)
            AutomaticMemoryReminder.apply(card, true, 1000)
            assertEquals(1500L, card.getLong("reminderAt"))
            assertEquals(state, card.getString("reminderState"))
        }
    }
}
