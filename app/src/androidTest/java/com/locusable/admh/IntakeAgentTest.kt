package com.locusable.admh

import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.application.intake.IntakeAgent
import com.locusable.admh.application.intake.IntakeCommitter
import com.locusable.admh.application.intake.IntakeWorker
import com.locusable.admh.application.reminders.ReminderDelivery
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.memory.CardMemoryRepository
import com.locusable.admh.domain.card.MemoryExtractionParser
import com.locusable.admh.domain.memory.CardMemory
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IntakeAgentTest {
    private fun draft(text: String) = JSONObject().put("text", text).put("category", "note")

    @Test fun invalidCommandsTerminateWithoutUnboundedCalls() = runBlocking {
        var calls = 0
        val result = runCatching { IntakeAgent(next = { calls++; "not JSON" }, search = { emptyList() }, prepare = { text, _, _ -> draft(text) }).run("原文") }
        assertTrue(result.isFailure)
        assertEquals(24, calls)
    }

    @Test fun ambiguousReminderAsksForDateBeforeItCanBecomeANote() = runBlocking {
        val commands = ArrayDeque(listOf("""{"tool":"clarify","issue":"time","question":"哪一天几点还钱？"}"""))
        val result = IntakeAgent(
            next = { commands.removeFirst() },
            search = { emptyList() }, prepare = { text, _, _ -> draft(text) },

        ).run("那一天提醒我还钱。").single()
        assertEquals("needs_confirmation", result.getString("aiState"))
        assertEquals("time", result.getJSONObject("intakeReview").getString("issue"))
    }

    @Test fun atomicCommitSharesAudioAndSupportsIndependentMutationAndDeletion() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = CardRepository.save(context, floatArrayOf(0.1f), "甲，乙")!!
        try {
            CardRepository.update(context, id) { it.put("aiState", "pending") }
            val source = CardRepository.get(context, id)!!
            assertTrue(IntakeCommitter.commitIntake(context, source, listOf(draft("甲，"), draft("乙"))))
            assertFalse(IntakeCommitter.commitIntake(context, source, listOf(draft("甲，"), draft("乙"))))
            val cards = CardRepository.list(context).filter { it.sourceId == id }
            assertEquals(2, cards.size)
            assertTrue(cards.all { it.audio == source.audio && it.sourceText == "甲，乙" && it.vectorEligible })
            assertFalse(cards.any { it.id == id })
            LegacyCardFixtures.archive(context, cards[0].id)
            assertTrue(CardRepository.get(context, cards[0].id)!!.archived)
            assertFalse(CardRepository.get(context, cards[1].id)!!.archived)
            CardRepository.delete(context, cards[0].id)
            assertTrue(source.audio.exists())
            assertNull(CardRepository.get(context, cards[0].id))
            assertEquals(1, CardRepository.list(context).count { it.sourceId == id })
            CardRepository.delete(context, cards[1].id)
            assertFalse(source.audio.exists())
            assertFalse(CardRepository.list(context).any { it.sourceId == id })
        } finally { CardRepository.delete(context, id) }
    }

    @Test fun staleOrFabricatedCommitCannotReplaceSource() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = CardRepository.save(context, floatArrayOf(0.1f), "甲，乙")!!
        try {
            CardRepository.update(context, id) { it.put("aiState", "pending") }
            val source = CardRepository.get(context, id)!!
            assertTrue(runCatching { IntakeCommitter.commitIntake(context, source, listOf(draft("编造"))) }.isFailure)
            LegacyCardFixtures.archive(context, id)
            assertFalse(IntakeCommitter.commitIntake(context, source, listOf(draft("甲，"), draft("乙"))))
            assertEquals("甲，乙", CardRepository.get(context, id)!!.text)
        } finally { CardRepository.delete(context, id) }
    }

    @Test fun singleCardKeepsIdentity() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = CardRepository.save(context, floatArrayOf(0.1f), "甲")!!
        try {
            CardRepository.update(context, id) { it.put("aiState", "pending") }
            val expected = CardRepository.get(context, id)!!
            CardRepository.update(context, id) { it.put("reminderText", "metadata update") }
            assertTrue(IntakeCommitter.commitIntake(context, expected, listOf(draft("甲"))))
            assertEquals(id, CardRepository.list(context).single { it.sourceId == id }.id)
        } finally { CardRepository.delete(context, id) }
    }

    @Test fun sourceActionsArrivingAfterSplitApplyToAllSurvivingCards() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = CardRepository.save(context, floatArrayOf(0.1f), "甲，乙")!!
        try {
            CardRepository.update(context, id) { it.put("aiState", "pending") }
            assertTrue(IntakeCommitter.commitIntake(context, CardRepository.get(context, id)!!, listOf(draft("甲，"), draft("乙"))))
            assertTrue(CardRepository.update(context, id) { it.put("reminderText", "metadata update") })
            LegacyCardFixtures.archive(context, id)
            val cards = CardRepository.list(context).filter { it.sourceId == id }
            assertEquals(2, cards.size)
            assertTrue(cards.all { it.archived && it.revision == 1 })
            assertTrue(CardRepository.indexedSearch(context, "甲", "").first.none { it.sourceId == id })
        } finally { CardRepository.delete(context, id) }
    }

    @Test fun sharedSourceReminderDeliveryDoesNotChangeSibling() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("liveReminder") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = CardRepository.save(context, FloatArray(160) { 0.1f }, "提醒喝水。笔记。")!!
        try {
            CardRepository.update(context, id) { it.put("aiState", "pending") }
            val due = System.currentTimeMillis() - 1000
            val todo = draft("提醒喝水。").put("category", "todo").put("reminderText", "喝水")
                .put("reminderAt", due).put("reminderState", "scheduled")
            IntakeCommitter.commitIntake(context, CardRepository.get(context, id)!!, listOf(todo, draft("笔记。")))
            ReminderDelivery.deliver(context, "$id-c0", due)
            assertEquals("delivered", CardRepository.get(context, "$id-c0")!!.reminderState)
            assertEquals("note", CardRepository.get(context, "$id-c1")!!.category)
            assertEquals("none", CardRepository.get(context, "$id-c1")!!.reminderState)
            val revision = CardRepository.get(context, "$id-c0")!!.revision
            ReminderDelivery.deliver(context, "$id-c0", due)
            assertEquals(revision, CardRepository.get(context, "$id-c0")!!.revision)
        } finally { CardRepository.delete(context, id) }
    }

    @Test fun configuredModelsProduceMultipleCardsThroughWorker() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("liveAi") == "true")
        val context = instrumentation.targetContext
        org.junit.Assume.assumeTrue("No verified AI configuration on emulator", AiSettings.ready(context))
        val id = CardRepository.save(context, FloatArray(160) { 0.1f }, "午饭花了35元。十分钟后提醒我买药。")!!
        try {
            IntakeWorker.enqueue(context, id)
            kotlinx.coroutines.withTimeout(270_000) {
                while (CardRepository.get(context, id)!!.aiState == "pending") kotlinx.coroutines.delay(300)
            }
            val source = CardRepository.get(context, id)!!
            assertEquals(source.aiError, "ready", source.aiState)
            val cards = CardRepository.list(context).filter { it.sourceId == id }
            assertEquals(2, cards.size)
            assertEquals(setOf("ledger", "todo"), cards.map { it.category }.toSet())
            assertEquals(0, "35".toBigDecimal().compareTo(cards.single { it.category == "ledger" }.ledgerEntry!!.amount.toBigDecimal()))
            assertEquals("scheduled", cards.single { it.category == "todo" }.reminderState)
        } finally { CardRepository.delete(context, id) }
    }

    @Test fun configuredModelsResolveItemFromActiveMemory() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("liveAi") == "true")
        val context = instrumentation.targetContext
        org.junit.Assume.assumeTrue(AiSettings.ready(context))
        val oldId = CardRepository.save(context, floatArrayOf(0.1f), "银色胶卷相机放在玄关")!!
        val id = CardRepository.save(context, floatArrayOf(0.1f), "上次那台胶卷相机现在放在书柜里。")!!
        try {
            CardRepository.update(context, oldId) {
                it.put("aiState", "ready").put("category", "item")
                    .put("items", org.json.JSONArray("""[{"name":"银色胶卷相机","location":"玄关"}]"""))
            }
            IntakeWorker.enqueue(context, id)
            kotlinx.coroutines.withTimeout(100_000) {
                while (CardRepository.get(context, id)!!.aiState == "pending") kotlinx.coroutines.delay(250)
            }
            val result = CardRepository.get(context, id)!!
            assertEquals(result.aiError, "ready", result.aiState)
            assertEquals("item", result.category)
            assertEquals("银色胶卷相机", result.items.single().name)
            assertTrue(result.items.single().location.contains("书柜"))
            assertEquals(oldId, RecordingDatabase.get(context).read(id)!!
                .getJSONObject("memoryReference").getString("id"))
        } finally {
            CardRepository.delete(context, id)
            CardRepository.delete(context, oldId)
        }
    }

    @Test fun retrievalHandlesChineseTermsAndNonNormalizedVectors() {
        assertTrue(CardMemoryRepository.terms("我的护照").contains("护照"))
        assertEquals(1.0, CardMemoryRepository.cosine(floatArrayOf(2f, 0f), floatArrayOf(3f, 0f)), 0.00001)
        assertEquals(0.0, CardMemoryRepository.cosine(floatArrayOf(0f), floatArrayOf(0f)), 0.00001)
    }
}
