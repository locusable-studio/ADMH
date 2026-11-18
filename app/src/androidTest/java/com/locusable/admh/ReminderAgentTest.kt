package com.locusable.admh

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.ai.*
import com.locusable.admh.application.intake.CardMutationTool
import com.locusable.admh.application.intake.IntakeAgent
import com.locusable.admh.application.intake.IntakeToolExecutor
import com.locusable.admh.application.intake.MutationInput
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.memory.CardMemoryRepository
import com.locusable.admh.domain.memory.CardMemory
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReminderAgentTest {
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
                } }, search = { CardMemoryRepository.search(context, it, id) }, execute = tools::execute, complete = tools::settle).run(source)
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
            com.locusable.admh.data.RecordStorage.database(context).sourceIds().forEach { CardRepository.delete(context, it) }
            folder.deleteRecursively()
        }
    }

    @Test fun invalidIsoDoesNotBecomeADefaultTime() = runBlocking {
        val memory = CardMemory("id", 0, "取快递", "todo", 0)
        val error = runCatching { CardMutationTool.execute(MutationInput("改到下午三点", "update",
            JSONObject().put("reminderTime", "15:00"), memory)) }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(error!!.message!!.contains("UTC偏移"))
    }
}
