package com.locusable.admh

import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.agent.*
import com.locusable.admh.application.intake.CardExtractionTool
import com.locusable.admh.application.intake.CardMutationTool
import com.locusable.admh.application.intake.DraftPreparer
import com.locusable.admh.application.intake.ExtractionInput
import com.locusable.admh.application.intake.IntakeAgent
import com.locusable.admh.application.intake.IntakeSkills
import com.locusable.admh.application.intake.IntakeWorker
import com.locusable.admh.application.intake.MutationInput
import com.locusable.admh.data.index.VectorIndexWorker
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.memory.CardMemory
import com.locusable.admh.tools.ToolValidationException
import com.locusable.admh.application.agent.runResultTool
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SkillPipelineTest {
    private fun intent() = JSONObject().put("mode", "auto").put("category", "auto").put("quote", "")
    private fun entry(text: String, category: String, data: JSONObject) = JSONObject().put("text", text)
        .put("intent", intent()).put("draft", JSONObject().put("category", category).put("data", data))
    private fun submit(vararg entries: JSONObject) = JSONObject().put("tool", "submit").put("entries", JSONArray(entries.toList())).toString()
    private suspend fun prepare(text: String, draft: JSONObject, memory: CardMemory?) = DraftPreparer.prepare(
        InstrumentationRegistry.getInstrumentation().targetContext,
        CardRecord("test", File("unused"), text, 1794225600000L), draft, memory = memory)

    @Test fun eachCategoryRunsItsOwnStructuredContract() = runBlocking {
        val examples = listOf(
            Triple("note", "记下一个想法", JSONObject().put("contentParts", JSONArray().put("记下一个想法"))),
            Triple("item", "车停在负一层", JSONObject().put("items", JSONArray().put(JSONObject().put("name", "车").put("location", "负一层")))),
            Triple("measurement", "体重68公斤", JSONObject().put("entry", JSONObject().put("metric", "体重").put("value", "68").put("unit", "公斤"))),
            Triple("ledger", "买书花了30元", JSONObject().put("entry", JSONObject().put("amount", "30").put("amount_text", "30元")
                .put("direction", "expense").put("currency", "CNY").put("people", JSONArray()).put("items", JSONArray().put("书")))),
            Triple("todo", "明天提醒我取快递", JSONObject().put("content", "取快递").put("due_at", JSONObject.NULL)
                .put("needs_confirmation", true).put("time_complete", false)
                .put("time_evidence", JSONObject().put("date", JSONArray().put("明天")).put("time", JSONArray()).put("relative", JSONArray())))
        )
        for ((category, source, data) in examples) {
            val draft = runResultTool(CardExtractionTool, ExtractionInput(source,
                JSONObject().put("category", category).put("data", data), null, ::prepare))
            assertEquals(category, draft.getString("category"))
        }
        assertEquals(3, IntakeSkills.registered.map { it.id }.distinct().size)
    }

    @Test fun malformedFieldReturnsSkillAndPathThenRepairsInOneRetry() = runBlocking {
        val source = "体重68公斤"
        var calls = 0
        var preparations = 0

        val result = IntakeAgent(next = { history ->
            if (calls > 0) {
                val failure = JSONObject(history.getJSONObject(history.length() - 1).getString("content"))
                    .getJSONObject("error")
                assertEquals("classify_extract", failure.getString("skill"))
                assertEquals("entries[0].draft.data.entry.value", failure.getString("field"))
            }
            val data = JSONObject().put("entry", JSONObject().put("metric", "体重")
                .put("value", if (calls++ == 0) 68 else "68").put("unit", "公斤"))
            submit(entry(source, "measurement", data))
        }, search = { error("不应检索") }, prepare = { text, draft, memory -> preparations++; prepare(text, draft, memory) }).run(source)
        assertEquals(2, calls)
        assertEquals(1, preparations)
        assertEquals("68", result.single().getJSONObject("measurementEntry").getString("value"))
    }

    @Test fun batchRequiresIntentAndCoverageBeforePreparingAnything() = runBlocking {
        val missingIntent = entry("甲", "note", JSONObject()).apply { remove("intent") }
        val error = runCatching { CardExtractionTool.validateBatch("甲", JSONArray().put(missingIntent)) }.exceptionOrNull() as ToolValidationException
        assertEquals("resolve_intent", error.skill)
        assertEquals("entries[0].intent", error.field)
        var prepared = 0
        var calls = 0
        IntakeAgent(next = {
            if (calls++ == 0) submit(entry("甲", "note", JSONObject()), entry("改写的乙", "note", JSONObject()))
            else submit(entry("甲", "note", JSONObject()), entry("乙", "note", JSONObject()))
        }, search = { emptyList() }, prepare = { text, draft, memory -> prepared++; prepare(text, draft, memory) }).run("甲乙")
        assertEquals(2, prepared)
        assertEquals(2, calls)
    }

    @Test fun mutationRejectsUnknownFieldsAndUnrecalledTargets() = runBlocking {
        val target = CardMemory("card", 1, "旧笔记", "note", 0)
        val failure = runCatching { runResultTool(CardMutationTool,
            MutationInput("修改笔记", "update", JSONObject().put("archived", true), target)) }.exceptionOrNull() as ToolValidationException
        assertEquals("mutate_card", failure.skill)
        assertEquals("patch.archived", failure.field)
        assertTrue(runCatching { runResultTool(CardMutationTool,
            MutationInput("归档笔记", "archive", JSONObject(), null)) }.exceptionOrNull() is ToolValidationException)
    }

    @Test fun cancellationNeverBecomesARepairRequest() = runBlocking {
        val failure = runCatching { runResultTool(CardExtractionTool, ExtractionInput("原文",
            JSONObject().put("category", "note").put("data", JSONObject()), null,
            { _, _, _ -> throw CancellationException("cancelled") })) }.exceptionOrNull()
        assertTrue(failure is CancellationException)
    }

    @Test fun persistedWorkerNamesStillResolveAfterPackageMigration() {
        assertTrue(IntakeWorker::class.java.isAssignableFrom(Class.forName("com.locusable.admh.ai.AnalysisWorker")))
        assertTrue(VectorIndexWorker::class.java.isAssignableFrom(Class.forName("com.locusable.admh.speech.ContentVectorWorker")))
    }
}
