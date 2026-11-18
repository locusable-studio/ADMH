package com.locusable.admh

import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.ai.*
import com.locusable.admh.application.intake.DraftPreparer
import com.locusable.admh.application.intake.IntakeAgent
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.memory.CardMemory
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IntakeBatchTest {
    private fun entry(text: String, category: String = "note", data: JSONObject = JSONObject()) =
        JSONObject().put("evidence", JSONArray(listOf(text))).put("operation", "create").put("draft", JSONObject().put("category", category).put("data", data))
    private fun submit(vararg entries: JSONObject) = JSONObject().put("tool", "submit")
        .put("entries", JSONArray(entries.map { it.put("intent", JSONObject().put("mode", "auto").put("category", "auto").put("quote", "")) })).toString()
    private suspend fun prepare(text: String, draft: JSONObject, memory: CardMemory?): JSONObject =
        DraftPreparer.prepare(InstrumentationRegistry.getInstrumentation().targetContext,
            CardRecord("test", File("unused"), text, 1794225600000L, zoneId = "Asia/Shanghai"), draft, memory = memory)

    @Test fun malformedTimeMetadataReturnsToAgentBeforeClarification() = runBlocking {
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

            val result = IntakeAgent(next = { history ->
                if (calls++ > 0) {
                    assertTrue(history.toString().contains("error"))
                    """{"tool":"clarify","issue":"time","question":"明天几点取快递？"}"""
                } else submit(entry(source, "todo", bad))
            }, search = { emptyList() }, prepare = ::prepare).run(source)
            assertEquals(2, calls)
            assertEquals("明天几点取快递？", result.single().getJSONObject("intakeReview").getString("question"))
        }
    }

    @Test fun splitTurnTimeRepairsInternallyWithoutAnotherQuestion() = runBlocking {
        val source = "明天提醒我取快递\n下午三点"
        val data = JSONObject().put("content", "明天下午三点取快递")
            .put("due_at", "2026-11-10T15:00:00+08:00")
            .put("time_phrase", "明天下午三点").put("time_complete", true).put("needs_confirmation", false)
        var calls = 0
        val result = IntakeAgent(next = { history ->
            if (calls++ > 0) {
                assertTrue(history.toString().contains("time_evidence"))
                data.put("time_evidence", JSONObject().put("date", JSONArray(listOf("明天")))
                    .put("time", JSONArray(listOf("下午三点"))).put("relative", JSONArray()))
            }
            submit(entry(source, "todo", data))
        }, search = { emptyList() }, prepare = ::prepare).run(source)
        assertEquals(2, calls)
        assertEquals("scheduled", result.single().getString("reminderState"))
    }

    @Test fun multipleCardsNeedOnlyOneGeneration() = runBlocking {
        var calls = 0
        val result = IntakeAgent(next = {
            calls++
            submit(entry("记下这个想法。"), entry("体重68公斤。", "measurement", JSONObject()
                .put("entry", JSONObject().put("metric", "体重").put("value", "68").put("unit", "公斤"))))
        }, search = { error("No search needed") }, prepare = ::prepare).run("记下这个想法。体重68公斤。")
        assertEquals(1, calls)
        assertEquals(listOf("note", "measurement"), result.map { it.getString("category") })
    }

    @Test fun invalidBatchIsDiscardedBeforeRepair() = runBlocking {
        var calls = 0
        val result = IntakeAgent(next = { history ->
            if (calls++ == 0) submit(entry("甲，"), entry("改写的乙")) else {
                assertTrue(history.toString().contains("error"))
                submit(entry("甲，"), entry("乙"))
            }
        }, search = { emptyList() }, prepare = ::prepare).run("甲，乙")
        assertEquals(2, calls)
        assertEquals(listOf("甲，", "乙"), result.map { it.getString("text") })
    }

    @Test fun unclearInputStaysInConversation() = runBlocking {
        val result = IntakeAgent(next = { """{"tool":"clarify","issue":"reference","question":"要归档哪一条？"}""" },
            search = { emptyList() }, prepare = ::prepare).run("把那个归档")
        assertEquals("needs_confirmation", result.single().getString("aiState"))
    }

    @Test fun batchOperationUsesRetrievedIdentityAndRevision() = runBlocking {
        val memory = CardMemory("card-1", 7, "交房租", "todo", 1794225600000L)
        var calls = 0
        val result = IntakeAgent(next = {
            if (calls++ == 0) """{"tool":"search","query":"交房租"}""" else submit(
                JSONObject().put("text", "交房租完成了").put("operation", "complete")
                    .put("memoryId", memory.id).put("reference", "交房租").put("patch", JSONObject()))
        }, search = { listOf(memory) }, prepare = ::prepare).run("交房租完成了")
        assertEquals(2, calls)
        assertEquals(7, result.single().getJSONObject("memoryReference").getInt("revision"))
        assertEquals("complete", result.single().getString("operation"))
    }

    @Test fun missingClockCannotBePublished() = runBlocking {
        val source = "明天提醒我开车"
        val data = JSONObject().put("content", "明天开车").put("due_at", "2026-11-10T12:00:00+08:00")
            .put("time_phrase", "明天").put("time_complete", false).put("needs_confirmation", false)
        var calls = 0
        val result = IntakeAgent(next = { history ->
            if (calls++ == 0) submit(entry(source, "todo", data)) else {
                assertTrue(history.toString().contains("error"))
                """{"tool":"clarify","issue":"time","question":"明天几点开车？"}"""
            }
        }, search = { emptyList() }, prepare = ::prepare).run(source)
        assertEquals("needs_confirmation", result.single().getString("aiState"))
        assertEquals(0L, result.single().getLong("reminderAt"))
    }

    @Test fun inventedLedgerAmountCannotPassLocalValidation() = runBlocking {
        val data = JSONObject().put("entry", JSONObject().put("amount", "300").put("amount_text", "30元")
            .put("direction", "expense").put("currency", "CNY").put("people", JSONArray()).put("items", JSONArray()))
        assertTrue(runCatching { prepare("午饭花了30元", entry("", "ledger", data).getJSONObject("draft"), null) }.isFailure)
    }
}
