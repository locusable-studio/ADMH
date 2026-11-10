package com.locusable.cuip

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.agent.CardTask
import com.locusable.cuip.agent.IntakeAgent
import com.locusable.cuip.agent.IntakeReview
import com.locusable.cuip.agent.IntakeVerdict
import com.locusable.cuip.ai.AiConfig
import com.locusable.cuip.ai.CardTaskProtocol
import com.locusable.cuip.application.conversation.ConversationCoordinator
import com.locusable.cuip.application.intake.IntakeCommitter
import com.locusable.cuip.data.CardRepository
import com.locusable.cuip.domain.memory.CardMemory
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CardTaskRoutingTest {
    private suspend fun isolated(block: suspend (Context) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "card-task-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getFilesDir() = root }
        try { block(context) } finally { root.deleteRecursively() }
    }

    @Test fun decisionChoicesAreClosedAndCompletionRequiresActualContext() {
        fun parse(value: String, pending: Boolean = false, completed: Boolean = false) =
            CardTaskProtocol.parse("""{"answers":{"task":{"type":"choice","choice":"$value"}}}""", pending, completed)
        assertEquals(CardTask.CLARIFY, parse("acknowledge"))
        assertEquals(CardTask.CLARIFY, parse("acknowledge", true, true))
        assertEquals(CardTask.ACKNOWLEDGE, parse("acknowledge", false, true))
        assertEquals(CardTask.CLARIFY, parse("continue"))
        assertEquals(CardTask.CONTINUE, parse("continue", true))
        assertEquals(CardTask.CLARIFY, parse("cancel"))
        assertEquals(CardTask.CANCEL, parse("cancel", true))
        val request = CardTaskProtocol.request(AiConfig(), "今天几号", JSONArray(), false, false)
        assertEquals(listOf("task"), request.getJSONObject("questions").keys().asSequence().toList())
        try { parse("chat"); fail("Unknown decision must be rejected") } catch (_: NoSuchElementException) { }
    }

    @Test fun freeReplyIsRejectedInsteadOfAnsweringAnUnrelatedQuestion() = runBlocking {
        var count = 0
        val result = IntakeAgent(
            next = { history ->
                if (count++ == 0) """{"tool":"reply","message":"10月8号"}"""
                else {
                    assertTrue(history.toString().contains("不允许此工具"))
                    """{"tool":"clarify","issue":"intent","question":"你想记录什么内容？"}"""
                }
            }, search = { error("No card query") }, review = { _, _, _ -> error("No draft") },
        ).run("今天几号")
        assertEquals("needs_confirmation", result.single().getString("aiState"))
        assertFalse(result.single().has("conversationReply"))
    }

    @Test fun unrelatedQuestionIsExcludedWhenUserStartsRecordingThenContinues() = runBlocking {
        isolated { context ->
            val id = CardRepository.save(context, FloatArray(160), "今天几号")!!
            var record = CardRepository.get(context, id)!!
            record = ConversationCoordinator.routeTask(context, record, CardTask.CLARIFY)
            IntakeCommitter.commitIntake(context, record, IntakeReview.unresolved(record.text, emptyList(),
                IntakeVerdict("clarify", "intent", question = "你想记录什么内容？")))
            assertTrue(CardRepository.list(context).none { it.intakeComplete })
            suspend fun append(text: String) {
                val current = CardRepository.get(context, id)!!
                ConversationCoordinator.appendConversation(context, id, current.revision,
                    "${System.currentTimeMillis()}-${UUID.randomUUID()}", FloatArray(160), text)
            }
            append("明天提醒我取快递")
            record = ConversationCoordinator.routeTask(context, CardRepository.get(context, id)!!, CardTask.RECORD)
            assertEquals("明天提醒我取快递", record.text)
            IntakeCommitter.commitIntake(context, record, IntakeReview.unresolved(record.text, emptyList(),
                IntakeVerdict("clarify", "time", question = "明天几点？")))
            append("下午三点")
            record = ConversationCoordinator.routeTask(context, CardRepository.get(context, id)!!, CardTask.CONTINUE)
            assertEquals(CardTask.RECORD, ConversationCoordinator.routedTask(context, id))
            assertEquals("明天提醒我取快递\n下午三点", record.text)
            assertFalse(ConversationCoordinator.conversationContext(context, id)!!.contains("今天几号"))
            assertTrue(ConversationCoordinator.modelMessages(context, record).toString().contains("今天几号"))
        }
    }

    @Test fun queryCannotSubmitAndShowsOnlyCurrentStoredCardData() = runBlocking {
        isolated { context ->
            val target = CardRepository.save(context, FloatArray(160), "车在负一层")!!
            CardRepository.update(context, target) {
                it.put("aiState", "ready").put("category", "item").put("items", JSONArray().put(JSONObject()
                    .put("name", "车").put("location", "负三层")))
            }
            val card = CardRepository.get(context, target)!!
            val id = CardRepository.save(context, FloatArray(160), "车在哪")!!
            val record = ConversationCoordinator.routeTask(context, CardRepository.get(context, id)!!, CardTask.QUERY)
            var step = 0
            val drafts = IntakeAgent(next = { history ->
                when (step++) {
                    0 -> """{"tool":"submit","entries":[]}"""
                    1 -> { assertTrue(history.toString().contains("不允许此工具")); """{"tool":"search","query":"车"}""" }
                    else -> JSONObject().put("tool", "show_cards").put("ids", JSONArray().put(target)).toString()
                }
            }, search = { listOf(CardMemory(target, card.revision, card.text, "item", card.createdAt)) },
                review = { _, _, _ -> error("Query cannot write") }).run(record.text, task = CardTask.QUERY)
            assertTrue(IntakeCommitter.commitIntake(context, record, drafts))
            assertEquals("车 · 负三层", ConversationCoordinator.messages(context).last().text)
            assertEquals(listOf(target), CardRepository.list(context).map { it.id })
            assertFalse(IntakeCommitter.commitIntake(context, record, drafts))
        }
    }

    @Test fun queryRejectsCardsArchivedAfterRecall() = runBlocking {
        isolated { context ->
            val target = CardRepository.save(context, FloatArray(160), "钥匙在桌上")!!
            CardRepository.update(context, target) { it.put("aiState", "ready").put("category", "note") }
            val card = CardRepository.get(context, target)!!
            val id = CardRepository.save(context, FloatArray(160), "钥匙在哪")!!
            val record = ConversationCoordinator.routeTask(context, CardRepository.get(context, id)!!, CardTask.QUERY)
            val draft = JSONObject().put("text", record.text).put("queryCards",
                JSONArray().put(JSONObject().put("id", target).put("revision", card.revision)))
            CardRepository.archive(context, target)
            try { IntakeCommitter.commitIntake(context, record, listOf(draft)); fail("Archived memory cannot answer") }
            catch (_: IllegalStateException) { }
            assertFalse(CardRepository.get(context, id)!!.archived)
        }
    }
}
