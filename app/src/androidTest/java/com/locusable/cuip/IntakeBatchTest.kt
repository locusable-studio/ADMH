package com.locusable.cuip

import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.agent.IntakeAgent
import com.locusable.cuip.agent.IntakeVerdict
import com.locusable.cuip.ai.*
import com.locusable.cuip.application.intake.DraftPreparer
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.domain.memory.CardMemory
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IntakeBatchTest {
    private fun entry(text: String, category: String = "note", data: JSONObject = JSONObject()) =
        JSONObject().put("text", text).put("draft", JSONObject().put("category", category).put("data", data))
    private fun submit(vararg entries: JSONObject) = JSONObject().put("tool", "submit")
        .put("entries", JSONArray(entries.map { it.put("intent", JSONObject().put("mode", "auto").put("category", "auto").put("quote", "")) })).toString()
    private suspend fun prepare(text: String, draft: JSONObject, memory: CardMemory?): JSONObject =
        DraftPreparer.prepare(InstrumentationRegistry.getInstrumentation().targetContext,
            CardRecord("test", File("unused"), text, 1794225600000L, zoneId = "Asia/Shanghai"), draft, memory = memory)

    @Test fun malformedTimeMetadataIsRepairedBeforeReview() = runBlocking {
        val source = "明天提醒我取快递"
        val original = JSONObject().put("content", "取快递").put("due_at", JSONObject.NULL)
            .put("needs_confirmation", true)
        for (bad in listOf(
            JSONObject(original.toString()),
            JSONObject(original.toString()).put("time_complete", "false"),
            JSONObject(original.toString()).put("time_complete", false).put("time_evidence",
                JSONObject().put("date", JSONArray(listOf("后天"))).put("time", JSONArray()).put("relative", JSONArray()))
        )) {
            var calls = 0
            var reviews = 0
            val result = IntakeAgent(next = { history ->
                val data = if (calls++ == 0) bad else {
                    assertTrue(history.toString().contains("error"))
                    JSONObject(original.toString()).put("time_complete", false)
                }
                submit(entry(source, "todo", data))
            }, search = { emptyList() }, prepare = ::prepare,
                review = { _, _, _ ->
                    reviews++
                    IntakeVerdict("clarify", "time", question = "明天几点取快递？")
                }).run(source)
            assertEquals(2, calls)
            assertEquals(1, reviews)
            assertEquals("明天几点取快递？", result.single().getJSONObject("intakeReview").getString("question"))
        }
    }

    @Test fun splitTurnTimeRepairsInternallyAndFinishesWithoutAnotherQuestion() = runBlocking {
        val source = "明天提醒我取快递\n下午三点"
        val data = JSONObject().put("content", "明天下午三点取快递")
            .put("due_at", "2026-11-10T15:00:00+08:00")
            .put("time_phrase", "明天下午三点").put("time_complete", true).put("needs_confirmation", false)
        var calls = 0
        var reviews = 0
        val result = IntakeAgent(next = { history ->
            if (calls++ > 0) {
                assertTrue(history.toString().contains("time_evidence"))
                data.put("time_evidence", JSONObject().put("date", JSONArray(listOf("明天")))
                    .put("time", JSONArray(listOf("下午三点"))).put("relative", JSONArray()))
            }
            submit(entry(source, "todo", data))
        }, search = { emptyList() }, prepare = ::prepare, review = { _, drafts, _ ->
            reviews++
            assertEquals("scheduled", drafts.single().getString("reminderState"))
            IntakeVerdict("complete", "none")
        }).run(source)
        assertEquals(2, calls)
        assertEquals(1, reviews)
        assertEquals("ready", result.single().getString("aiState"))
        assertEquals("complete", result.single().getJSONObject("intakeReview").getString("completion"))
    }

    @Test fun multipleCardsNeedOneGenerationAndOneReview() = runBlocking {
        var generations = 0
        var reviews = 0
        val result = IntakeAgent(next = {
            generations++
            submit(entry("记下这个想法。"), entry("体重68公斤。", "measurement", JSONObject()
                .put("entry", JSONObject().put("metric", "体重").put("value", "68").put("unit", "公斤"))))
        }, search = { error("独立记录无需检索") }, prepare = ::prepare,
            review = { _, drafts, _ -> reviews++; assertEquals(2, drafts.size); IntakeVerdict("complete", "none") }
        ).run("记下这个想法。体重68公斤。")
        assertEquals(1, generations)
        assertEquals(1, reviews)
        assertEquals(listOf("note", "measurement"), result.map { it.getString("category") })
    }

    @Test fun invalidBatchIsDiscardedBeforeRepair() = runBlocking {
        var generations = 0
        var reviews = 0
        val result = IntakeAgent(next = { history ->
            if (generations++ == 0) submit(entry("甲，"), entry("改写的乙")) else {
                assertTrue(history.toString().contains("error"))
                submit(entry("甲，"), entry("乙"))
            }
        }, search = { emptyList() }, prepare = ::prepare,
            review = { _, drafts, _ -> reviews++; assertEquals(2, drafts.size); IntakeVerdict("complete", "none") }
        ).run("甲，乙")
        assertEquals(2, generations)
        assertEquals(1, reviews)
        assertEquals(listOf("甲，", "乙"), result.map { it.getString("text") })
    }

    @Test fun reviewFeedbackRepairsBatchWithoutExtraExtractionRequests() = runBlocking {
        var generations = 0
        var reviews = 0
        val result = IntakeAgent(next = { history ->
            if (generations++ == 0) submit(entry("甲，乙")) else {
                assertTrue(history.toString().contains("rejectedDrafts"))
                submit(entry("甲，"), entry("乙"))
            }
        }, search = { emptyList() }, prepare = ::prepare,
            review = { _, _, _ -> if (reviews++ == 0) IntakeVerdict("continue", "split") else IntakeVerdict("complete", "none") }
        ).run("甲，乙")
        assertEquals(2, generations)
        assertEquals(2, reviews)
        assertEquals(2, result.size)
    }

    @Test fun unclearInputStaysInConversation() = runBlocking {
        val result = IntakeAgent(next = { submit(entry("把那个归档")) }, search = { emptyList() }, prepare = ::prepare,
            review = { _, _, _ -> IntakeVerdict("clarify", "reference", question = "要归档哪一条？") }
        ).run("把那个归档")
        assertEquals("needs_confirmation", result.single().getString("aiState"))
        assertEquals("要归档哪一条？", result.single().getJSONObject("intakeReview").getString("question"))
    }

    @Test fun batchOperationUsesRetrievedIdentityAndRevision() = runBlocking {
        val memory = CardMemory("card-1", 7, "交房租", "todo", 1794225600000L)
        var generations = 0
        val result = IntakeAgent(next = {
            if (generations++ == 0) """{"tool":"search","query":"交房租"}""" else submit(
                JSONObject().put("text", "交房租完成了").put("operation", "complete")
                    .put("memoryId", memory.id).put("reference", "交房租").put("patch", JSONObject()))
        }, search = { listOf(memory) }, prepare = ::prepare,
            review = { _, drafts, memories ->
                assertEquals(7, drafts.single().getJSONObject("memoryReference").getInt("revision"))
                assertEquals(listOf(memory), memories)
                IntakeVerdict("complete", "none")
            }
        ).run("交房租完成了")
        assertEquals(2, generations)
        assertEquals("complete", result.single().getString("operation"))
    }

    @Test fun missingClockCannotBePublishedEvenWhenReviewerApproves() = runBlocking {
        val source = "明天提醒我开车"
        val data = JSONObject().put("content", "明天开车").put("due_at", "2026-11-10T12:00:00+08:00")
            .put("time_phrase", "明天").put("time_complete", false).put("needs_confirmation", false)
        val result = IntakeAgent(next = { submit(entry(source, "todo", data)) }, search = { emptyList() }, prepare = ::prepare,
            review = { _, _, _ -> IntakeVerdict("complete", "none") }).run(source)
        assertEquals("error", result.single().getString("aiState"))
        assertEquals("continue", result.single().getJSONObject("intakeReview").getString("completion"))
        val draft = result.single().getJSONArray("proposedDrafts").getJSONObject(0)
        assertEquals(0L, draft.getLong("reminderAt"))
    }

    @Test fun inventedLedgerAmountCannotPassLocalValidation() = runBlocking {
        val data = JSONObject().put("entry", JSONObject().put("amount", "300").put("amount_text", "30元")
            .put("direction", "expense").put("currency", "CNY").put("people", JSONArray()).put("items", JSONArray()))
        try {
            prepare("午饭花了30元", entry("", "ledger", data).getJSONObject("draft"), null)
            fail("金额与原文不符必须拒绝")
        } catch (_: IllegalArgumentException) { }
    }
}
