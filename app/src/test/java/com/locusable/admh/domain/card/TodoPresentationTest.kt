package com.locusable.admh.domain.card

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class TodoPresentationTest {
    private val task = CardRecord("task", File("unused"), "周五交报告", 1, category = "todo",
        title = "交报告", reminderText = "提醒用户：周五交报告")

    @Test fun taskUsesOneCompleteTitleWithFallbacks() {
        assertEquals("周五交报告", task.todoTitle)
        assertEquals("交报告", task.copy(reminderText = "").todoTitle)
        assertEquals("周五交报告", task.copy(reminderText = "", title = "").todoTitle)
    }

    @Test fun extractedTimeIsVisibleWithoutClaimingReminderIsScheduled() {
        val candidate = task.copy(suggestedReminderAt = 200)
        assertEquals(200L, candidate.todoTime)
        assertFalse(candidate.hasActiveReminder)
        val scheduled = candidate.copy(reminderAt = 300, reminderState = "scheduled")
        assertEquals(300L, scheduled.todoTime)
        assertTrue(scheduled.hasActiveReminder)
        assertFalse(scheduled.copy(reminderState = "none").hasActiveReminder)
    }

    @Test fun bothCompletionStatesAreRecognized() {
        assertTrue(task.copy(reminderState = "completed").todoCompleted)
        assertTrue(task.copy(reminderState = "done").todoCompleted)
        assertFalse(task.todoCompleted)
        assertNull(task.copy(suggestedReminderAt = 0).todoTime)
    }
}
