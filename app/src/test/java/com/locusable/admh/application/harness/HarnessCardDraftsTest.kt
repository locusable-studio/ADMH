package com.locusable.admh.application.harness

import com.locusable.admh.agent.skill.ClassifyAndExtractSkill
import com.locusable.admh.agent.skill.SkillSchema
import com.locusable.admh.domain.card.*
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HarnessCardDraftsTest {
    private val task = CardRecord("task", File("unused"), "提交报告", 1, category = "todo", reminderText = "提交报告")

    @Test fun everySpecializedReadUsesTheWritableToolSchema() {
        val cards = listOf(task, task.copy(category = "item", items = listOf(ItemLocation("钥匙", "抽屉"))),
            task.copy(category = "measurement", measurementEntry = MeasurementEntry("体重", "65", "kg")),
            task.copy(category = "ledger", ledgerEntry = LedgerEntry("30", "expense", items = listOf("午餐"))))
        for (card in cards) SkillSchema.validate("classify", ClassifyAndExtractSkill.outputSchema,
            checkNotNull(HarnessCardDrafts.editable(card)), "structured")
        assertNull(HarnessCardDrafts.editable(task.copy(category = "note")))
    }

    @Test fun timelessTaskCanBeCreatedAndHasNoAlarm() {
        val data = HarnessCardDrafts.editable(task)!!.getJSONObject("data")
        val draft = HarnessCardDrafts.todo(data, task.text, null)
        assertEquals("todo", draft.getString("category"))
        assertEquals("提交报告", HarnessCardDrafts.body(draft))
        assertEquals(0L, draft.getLong("reminderAt"))
        assertEquals("none", draft.getString("reminderState"))
    }

    @Test fun editingTaskWithPastSuggestedDatePreservesItWithoutScheduling() {
        val previous = task.copy(suggestedReminderAt = 1_700_000_000_000L)
        val data = HarnessCardDrafts.editable(previous)!!.getJSONObject("data").put("content", "提交修订报告")
        val draft = HarnessCardDrafts.todo(data, "提交修订报告", previous)
        assertEquals(previous.suggestedReminderAt, draft.getLong("suggestedReminderAt"))
        assertEquals("提交修订报告", draft.getString("reminderText"))
        assertEquals("none", draft.getString("reminderState"))
    }

    @Test fun changingSuggestedTimeDoesNotMoveOrCancelExistingAlarm() {
        val previous = task.copy(reminderAt = 1_700_000_000_000L, reminderState = "scheduled")
        val data = HarnessCardDrafts.editable(previous)!!.getJSONObject("data")
            .put("due_at", "2030-01-02T10:00:00+08:00").put("time_phrase", "2030年1月2日10点")
        val draft = HarnessCardDrafts.todo(data, "改为2030年1月2日10点", previous)
        assertEquals(previous.reminderAt, draft.getLong("reminderAt"))
        assertEquals("scheduled", draft.getString("reminderState"))
        assertNotEquals(draft.getLong("suggestedReminderAt"), draft.getLong("reminderAt"))
        assertThrows(IllegalArgumentException::class.java) { HarnessCardDrafts.todo(data, "没有说时间", null) }
    }

    @Test fun structuredValuesRemainValidEvidenceWhenEditingAnotherField() {
        val ledger = task.copy(category = "ledger", ledgerEntry = LedgerEntry("30", "expense", people = listOf("小王")))
        val data = HarnessCardDrafts.editable(ledger)!!.getJSONObject("data")
        assertEquals(ledger.ledgerEntry, CardExtractionParser.parseLedger(data.toString(), data.toString()))
        val measurement = task.copy(category = "measurement", measurementEntry = MeasurementEntry("体重", "65", "kg"))
        val reading = HarnessCardDrafts.editable(measurement)!!.getJSONObject("data")
        assertEquals(measurement.measurementEntry, CardExtractionParser.parseMeasurement(reading.toString(), "体重：65 kg"))
    }
    @Test fun readingAndResavingDoesNotReplaceSuggestionWithEnabledAlarmTime() {
        val previous = task.copy(suggestedReminderAt = 1_700_000_000_000L,
            reminderAt = 1_800_000_000_000L, reminderState = "scheduled")
        val data = HarnessCardDrafts.editable(previous)!!.getJSONObject("data")
        val saved = HarnessCardDrafts.todo(data, task.text, previous)
        assertEquals(previous.suggestedReminderAt, saved.getLong("suggestedReminderAt"))
        assertEquals(previous.reminderAt, saved.getLong("reminderAt"))
    }

    @Test fun itemUpdateKeepsNameAndAcceptsNewLocationWithEvidence() {
        val previous = task.copy(category = "item", items = listOf(ItemLocation("钥匙", "抽屉")))
        val data = HarnessCardDrafts.editable(previous)!!.getJSONObject("data")
        data.getJSONArray("items").getJSONObject(0).put("location", "书桌")
        assertEquals(listOf(ItemLocation("钥匙", "书桌")),
            CardExtractionParser.parseItems(data.toString(), "钥匙原在抽屉，现在移到书桌"))
        assertThrows(IllegalArgumentException::class.java) { CardExtractionParser.parseItems(data.toString(), "钥匙在抽屉") }
    }

}
