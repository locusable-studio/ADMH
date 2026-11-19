package com.locusable.admh.domain.card

import com.locusable.admh.application.conversation.ChatAgentProtocol
import com.locusable.admh.tools.JsonSchema
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TodoReminderActionsTest {
    @Test fun cancellingClearsBothTimesAndKeepsTheTask() {
        val task = JSONObject().put("category", "todo").put("text", "提交报告").put("reminderText", "提交报告")
            .put("title", "报告").put("tags", JSONArray(listOf("工作")))
            .put("reminderAt", 200).put("suggestedReminderAt", 100).put("reminderState", "scheduled")
            .put("timeEvidence", JSONObject().put("relative", JSONArray(listOf("明天"))))
        TodoReminderActions.clear(task)
        assertEquals(0L, task.getLong("reminderAt"))
        assertEquals(0L, task.getLong("suggestedReminderAt"))
        assertEquals("none", task.getString("reminderState"))
        assertEquals("提交报告", task.getString("text"))
        assertEquals("提交报告", task.getString("reminderText"))
        assertEquals("报告", task.getString("title"))
        assertEquals("工作", task.getJSONArray("tags").getString(0))
        assertFalse(task.has("timeEvidence"))
        TodoReminderActions.clear(task)
        assertEquals("none", task.getString("reminderState"))
    }

    @Test fun cancellingDoesNotReopenCompletedTasks() {
        for (state in listOf("done", "completed")) {
            val task = JSONObject().put("category", "todo").put("reminderState", state)
            assertThrows(IllegalArgumentException::class.java) { TodoReminderActions.clear(task) }
            assertEquals(state, task.getString("reminderState"))
        }
    }

    @Test fun cancellationIsExposedAsATypedCardOperation() {
        val args = JSONObject().put("key", "cancel-alarm").put("changes", JSONArray().put(JSONObject()
            .put("operation", "cancel_reminder").put("id", "task").put("revision", 1)))
        JsonSchema.validate("apply_changes", ChatAgentProtocol.schemas().getValue("apply_changes"), args, "arguments")
        assertThrows(IllegalArgumentException::class.java) { TodoReminderActions.clear(JSONObject().put("category", "note")) }
    }
}
