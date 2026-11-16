package com.locusable.admh

import com.locusable.admh.application.intake.OperationFeedback
import com.locusable.admh.domain.card.CardChange
import com.locusable.admh.domain.card.ChangedValue
import org.junit.Assert.assertEquals
import org.junit.Test

class OperationFeedbackTest {
    @Test fun reminderFieldsWithIdenticalVisibleChangesProduceOneResult() {
        val before = java.time.Instant.parse("2026-11-11T07:00:00Z").toEpochMilli()
        val after = java.time.Instant.parse("2026-11-12T07:00:00Z").toEpochMilli()
        val changes = listOf(
            CardChange("取快递", ChangedValue.Text("2026-11-11 15:00"), ChangedValue.Text("2026-11-12 15:00")),
            CardChange("取快递", ChangedValue.Time(before, "Asia/Shanghai"), ChangedValue.Time(after, "Asia/Shanghai")),
        )
        assertEquals(1, OperationFeedback.describeAll(changes).size)
        assertEquals(2, OperationFeedback.describeAll(changes + CardChange("交房租",
            ChangedValue.Time(before, "Asia/Shanghai"), ChangedValue.Time(after, "Asia/Shanghai"))).size)
    }
}
