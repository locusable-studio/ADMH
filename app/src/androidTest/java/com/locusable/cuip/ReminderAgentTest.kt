package com.locusable.cuip

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.agent.IntakeAgent
import com.locusable.cuip.agent.IntakeVerdict
import com.locusable.cuip.agent.skill.CardMutationSkill
import com.locusable.cuip.agent.skill.MutationInput
import com.locusable.cuip.ai.*
import com.locusable.cuip.application.intake.IntakeToolExecutor
import com.locusable.cuip.data.CardRepository
import com.locusable.cuip.data.memory.CardMemoryRepository
import com.locusable.cuip.domain.memory.CardMemory
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

class ReminderAgentTest {
    private fun response(completion: String, issue: String, question: String = "") = JSONObject().put("status", "completed")
        .put("output", JSONArray().put(JSONObject().put("type", "message").put("content", JSONArray().put(JSONObject()
            .put("type", "output_text").put("text", JSONObject().put("completion", completion).put("issue", issue)
                .put("feedback", "核对时间依据").put("question", question).toString()))))).toString()

    @Test fun independentReviewsAgreeOnMissingTime() = runBlocking {
        var calls = 0
        val verdict = IntakeCompletionReview.evaluate(AiConfig(), AiConfig(), "明天提醒我取快递",
            listOf(JSONObject().put("category", "todo").put("reminderState", "needs_time")),
            System.currentTimeMillis(), "Asia/Shanghai", emptyList(), JSONArray()) { _, profile, request ->
            calls++
            if (profile == AiProfile.JEV) return@evaluate """{"answers":{"completion":{"choice":"clarify"},"issue":{"choice":"time"}}}"""
            assertTrue(request.getString("input").contains("needs_time"))
            response("clarify", "time", "明天几点提醒你？")
        }
        assertEquals("clarify", verdict.completion)
        assertEquals("明天几点提醒你？", verdict.question)
        assertEquals(2, calls)
    }

    @Test fun disagreementCanConcludeWithoutResubmittingCorrectDraft() = runBlocking {
        var generalCalls = 0
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val history = JSONArray().put(JSONObject().put("role", "user").put("content", "明天下午三点取快递"))
        val verdict = IntakeCompletionReview.evaluate(AiConfig(), AiConfig(), "明天下午三点取快递", emptyList(),
            System.currentTimeMillis(), "Asia/Shanghai", emptyList(), history) { _, profile, request ->
            if (profile == AiProfile.JEV) {
                started.complete(Unit)
                """{"answers":{"completion":{"choice":"clarify"},"issue":{"choice":"time"}}}"""
            } else {
                started.await()
                if (generalCalls++ > 0) {
                    assertTrue(request.getString("input").contains("decisionReview"))
                    assertTrue(request.getString("input").contains("明天下午三点取快递"))
                }
                response("complete", "none")
            }
        }
        assertEquals("complete", verdict.completion)
        assertEquals(2, generalCalls)
    }

    @Test fun legacyUntimedTodoCanBeScheduledAndThenRescheduledWithIsoTime() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(base.cacheDir, "reminder-agent-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getFilesDir() = folder }
        try {
            val targetId = CardRepository.save(context, FloatArray(160), "取快递")!!
            CardRepository.update(context, targetId) { it.put("category", "todo").put("aiState", "ready")
                .put("reminderText", "取快递").put("reminderState", "needs_time").put("reminderAt", 0)
                .put("zoneId", "Asia/Shanghai") }
            var at = ZonedDateTime.now(ZoneId.of("Asia/Shanghai")).plusDays(1).withHour(15).withMinute(0).withSecond(0).withNano(0)
            repeat(2) {
                val source = "把取快递的提醒改到${at.toOffsetDateTime()}"
                val id = CardRepository.save(context, FloatArray(160), source)!!
                val record = CardRepository.get(context, id)!!
                val tools = IntakeToolExecutor(context, record)
                var step = 0
                val result = IntakeAgent(next = { history -> when (step++) {
                    0 -> """{"tool":"search","query":"取快递"}"""
                    1 -> {
                        assertTrue(history.toString().contains("reminder"))
                        JSONObject().put("tool", "submit").put("entries", JSONArray().put(JSONObject()
                            .put("text", source).put("intent", JSONObject().put("mode", "auto").put("category", "auto").put("quote", ""))
                            .put("operation", "update").put("memoryId", targetId).put("reference", "取快递")
                            .put("patch", JSONObject().put("reminderTime", at.toOffsetDateTime().toString())))).toString()
                    }
                    else -> """{"tool":"complete"}"""
                } }, search = { CardMemoryRepository.search(context, it, id) }, execute = tools::execute, complete = tools::settle,
                    review = { _, drafts, memories ->
                        assertTrue(memories.single().toJson().has("reminder"))
                        assertEquals(at.toInstant().toEpochMilli(), drafts.single().getJSONObject("patch").getLong("reminderAt"))
                        assertFalse(drafts.single().getJSONObject("patch").has("reminderTime"))
                        IntakeVerdict("complete", "none")
                    }).run(source)
                tools.settle(result)
                val updated = CardRepository.get(context, targetId)!!
                assertEquals(at.toInstant().toEpochMilli(), updated.reminderAt)
                assertEquals("scheduled", updated.reminderState)
                assertEquals(listOf(targetId), CardRepository.list(context).filter { !it.archived }.map { it.id })
                val recalled = CardMemoryRepository.search(context, "取快递", id).single().toJson().getJSONObject("reminder")
                assertEquals(at.toOffsetDateTime().toString(), recalled.getString("due_at"))
                at = at.plusDays(1)
            }
        } finally {
            com.locusable.cuip.data.RecordStorage.database(context).sourceIds().forEach { CardRepository.delete(context, it) }
            folder.deleteRecursively()
        }
    }

    @Test fun invalidIsoDoesNotBecomeADefaultTime() = runBlocking {
        val memory = CardMemory("id", 0, "取快递", "todo", 0)
        val error = runCatching { CardMutationSkill.execute(MutationInput("改到下午三点", "update",
            JSONObject().put("reminderTime", "15:00"), memory)) }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(error!!.message!!.contains("UTC偏移"))
    }
}
