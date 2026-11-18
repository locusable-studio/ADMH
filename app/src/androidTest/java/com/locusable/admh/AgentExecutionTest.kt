package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.agent.AgentTranscript
import com.locusable.admh.application.conversation.ConversationCoordinator
import com.locusable.admh.application.intake.IntakeAgent
import com.locusable.admh.application.intake.IntakeToolExecutor
import com.locusable.admh.data.CardRepository
import com.locusable.admh.domain.memory.CardMemory
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgentExecutionTest {
    private suspend fun isolated(block: suspend (Context) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(base.cacheDir, "agent-execution-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getFilesDir() = folder }
        try { block(context) } finally { folder.deleteRecursively() }
    }

    private fun submit(source: String) = JSONObject().put("tool", "submit").put("entries", JSONArray().put(JSONObject()
        .put("text", source).put("intent", JSONObject().put("mode", "auto").put("category", "auto").put("quote", "")).put("draft", JSONObject().put("category", "note").put("data", JSONObject())))).toString()

    @Test fun realCommitReturnsToModelAndDuplicateSubmitCannotWriteAgain() = runBlocking {
        isolated { context ->
            val source = "明天去公园"
            val id = CardRepository.save(context, FloatArray(160), source)!!
            val record = CardRepository.get(context, id)!!
            val tools = IntakeToolExecutor(context, record)
            var calls = 0
            val result = IntakeAgent(next = { history ->
                when (calls++) {
                    0 -> submit(source)
                    1 -> {
                        assertTrue(CardRepository.get(context, id)!!.intakeComplete)
                        assertNull(ConversationCoordinator.conversation(context))
                        val messages = ConversationCoordinator.messages(context)
                        assertEquals(2, messages.size)
                        assertEquals(source, messages.first().text)
                        assertTrue(messages.last().text.contains(source))
                        assertEquals("tool", history.getJSONObject(history.length() - 1).getString("role"))
                        assertTrue(history.toString().contains("committed"))
                        submit(source)
                    }
                    else -> {
                        assertTrue(history.toString().contains("不能重复写入"))
                        """{"tool":"complete"}"""
                    }
                }
            }, search = { emptyList() }, prepare = { _, draft, _ -> draft },
                execute = tools::execute, complete = tools::settle,
                checkpoint = { ConversationCoordinator.checkpoint(context, tools.record, it) }).run(source)
            tools.settle(result)
            tools.publish()
            assertEquals(3, calls)
            assertEquals(1, CardRepository.list(context).size)
            assertEquals(record.revision + 1, CardRepository.get(context, id)!!.revision)
            assertEquals(2, ConversationCoordinator.messages(context).size)
            val trace = ConversationCoordinator.modelHistory(context)
            assertTrue((0 until trace.length()).any { trace.getJSONObject(it).optString("role") == "tool" })
            val projected = AgentTranscript.modelInput(trace)
            assertFalse((0 until projected.length()).any { projected.getJSONObject(it).optString("role") == "tool" })
        }
    }

    @Test fun queryIsReadOnlyUntilModelCompletesAndDoesNotCreateCard() = runBlocking {
        isolated { context ->
            val targetId = CardRepository.save(context, FloatArray(160), "车在负三层")!!
            CardRepository.update(context, targetId) { it.put("aiState", "ready").put("category", "note") }
            val target = CardRepository.get(context, targetId)!!
            val id = CardRepository.save(context, FloatArray(160), "车停在哪儿？")!!
            val record = CardRepository.get(context, id)!!
            val tools = IntakeToolExecutor(context, record)
            var step = 0
            val result = IntakeAgent(next = { history -> when (step++) {
                0 -> """{"tool":"search","query":"车"}"""
                1 -> JSONObject().put("tool", "show_cards").put("ids", JSONArray().put(targetId)).toString()
                else -> {
                    assertFalse(CardRepository.get(context, id)!!.archived)
                    assertTrue(history.toString().contains("负三层"))
                    """{"tool":"complete"}"""
                }
            } }, search = { listOf(CardMemory(targetId, target.revision, target.text, target.category, target.createdAt)) },
                execute = tools::execute, complete = tools::settle,
                checkpoint = { ConversationCoordinator.checkpoint(context, tools.record, it) }).run(record.text)
            tools.settle(result)
            tools.publish()
            assertEquals(listOf(targetId), CardRepository.list(context).map { it.id })
            assertEquals("车在负三层", ConversationCoordinator.messages(context).last().text)
        }
    }

    @Test fun modelFailureAfterCommitKeepsStoredCardAndReceipt() = runBlocking {
        isolated { context ->
            val id = CardRepository.save(context, FloatArray(160), "保留这个想法")!!
            val record = CardRepository.get(context, id)!!
            val tools = IntakeToolExecutor(context, record)
            var calls = 0
            val failed = runCatching { IntakeAgent(next = {
                if (calls++ == 0) submit(record.text) else throw java.io.IOException("offline")
            }, search = { emptyList() }, execute = tools::execute, complete = tools::settle).run(record.text) }
            assertTrue(failed.isFailure)
            assertTrue(tools.committed)
            assertEquals(2, ConversationCoordinator.messages(context).size)
            tools.publish()
            assertEquals(2, ConversationCoordinator.messages(context).size)
            assertTrue(CardRepository.get(context, id)!!.intakeComplete)
            assertEquals(1, CardRepository.list(context).size)
            assertTrue(ConversationCoordinator.messages(context).last().text.contains("保留这个想法"))
        }
    }
}
