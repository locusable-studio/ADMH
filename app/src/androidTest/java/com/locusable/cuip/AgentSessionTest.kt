package com.locusable.cuip

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.agent.IntakeAgent
import com.locusable.cuip.agent.IntakeReview
import com.locusable.cuip.agent.IntakeVerdict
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

class AgentSessionTest {
    private suspend fun isolated(block: suspend (Context) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "card-task-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getFilesDir() = root }
        try { block(context) } finally { root.deleteRecursively() }
    }

    @Test fun followupRestoresGoalQuestionAndToolResultsWithoutDuplicatingUserTurns() = runBlocking {
        isolated { context ->
            val id = CardRepository.save(context, FloatArray(160), "车停在哪儿？")!!
            val original = CardRepository.get(context, id)!!
            var step = 0
            val drafts = IntakeAgent(
                next = { if (step++ == 0) """{"tool":"search","query":"车"}"""
                    else """{"tool":"clarify","issue":"reference","question":"你说的是哪辆车？"}""" },
                checkpoint = { ConversationCoordinator.checkpoint(context, original, it) },
                search = { emptyList() }, review = { _, _, _ -> error("No writes") },
            ).run(original.text, ConversationCoordinator.modelMessages(context, original))
            assertEquals(original.revision, CardRepository.get(context, id)!!.revision)
            assertTrue(IntakeCommitter.commitIntake(context, original, drafts))
            val waiting = CardRepository.get(context, id)!!
            ConversationCoordinator.appendConversation(context, id, waiting.revision,
                "${System.currentTimeMillis()}-${UUID.randomUUID()}", FloatArray(160), "查询。")
            val current = CardRepository.get(context, id)!!
            val messages = ConversationCoordinator.modelMessages(context, current)
            assertEquals(6, messages.length())
            assertEquals("车停在哪儿？", messages.getJSONObject(0).getString("content"))
            assertEquals("tool", messages.getJSONObject(2).getString("role"))
            assertTrue(messages.getJSONObject(3).getString("content").contains("哪辆车"))
            assertEquals("查询。", messages.getJSONObject(5).getString("content"))
            ConversationCoordinator.checkpoint(context, current, messages)
            assertEquals(messages.toString(), ConversationCoordinator.modelMessages(context, current).toString())
            ConversationCoordinator.checkpoint(context, original, JSONArray().put(JSONObject().put("content", "stale")))
            assertEquals(messages.toString(), ConversationCoordinator.modelMessages(context, current).toString())
            assertEquals("车停在哪儿？\n查询。", current.text)
        }
    }

    @Test fun freeReplyIsRejectedInsteadOfAnsweringAnUnrelatedQuestion() = runBlocking {
        var count = 0
        val result = IntakeAgent(
            next = { history ->
                if (count++ == 0) """{"tool":"reply","message":"10月8号"}"""
                else {
                    assertTrue(history.toString().contains("未知工具"))
                    """{"tool":"clarify","issue":"intent","question":"你想记录什么内容？"}"""
                }
            }, search = { error("No card query") }, review = { _, _, _ -> error("No draft") },
        ).run("今天几号")
        assertEquals("needs_confirmation", result.single().getString("aiState"))
        assertFalse(result.single().has("conversationReply"))
    }

    @Test fun queryRequiresRecallAndShowsOnlyCurrentStoredCardData() = runBlocking {
        isolated { context ->
            val target = CardRepository.save(context, FloatArray(160), "车在负一层")!!
            CardRepository.update(context, target) {
                it.put("aiState", "ready").put("category", "item").put("items", JSONArray().put(JSONObject()
                    .put("name", "车").put("location", "负三层")))
            }
            val card = CardRepository.get(context, target)!!
            val id = CardRepository.save(context, FloatArray(160), "车在哪")!!
            val record = CardRepository.get(context, id)!!
            var step = 0
            val drafts = IntakeAgent(next = { history ->
                when (step++) {
                    0 -> JSONObject().put("tool", "show_cards").put("ids", JSONArray().put(target)).toString()
                    1 -> { assertTrue(history.toString().contains("必须先检索")); """{"tool":"search","query":"车"}""" }
                    else -> JSONObject().put("tool", "show_cards").put("ids", JSONArray().put(target)).toString()
                }
            }, search = { listOf(CardMemory(target, card.revision, card.text, "item", card.createdAt)) },
                review = { _, _, _ -> error("Query cannot write") }).run(record.text)
            assertTrue(IntakeCommitter.commitIntake(context, record, drafts))
            assertEquals("车 · 负三层", ConversationCoordinator.messages(context).last().text)
            assertEquals(listOf(target), CardRepository.list(context).map { it.id })
            assertFalse(IntakeCommitter.commitIntake(context, record, drafts))
        }
    }

    @Test fun emptySearchFinishesWithNoMatchInsteadOfAnotherIntentQuestion() = runBlocking {
        isolated { context ->
            val id = CardRepository.save(context, FloatArray(160), "车停在哪儿？")!!
            val record = CardRepository.get(context, id)!!
            var step = 0
            val drafts = IntakeAgent(next = {
                if (step++ == 0) """{"tool":"search","query":"车"}"""
                else """{"tool":"show_cards","ids":[]}"""
            }, search = { emptyList() }, review = { _, _, _ -> error("No writes") }).run(record.text)
            assertTrue(IntakeCommitter.commitIntake(context, record, drafts))
            assertEquals(appText(R.string.card_query_empty), ConversationCoordinator.messages(context).last().text)
            assertTrue(CardRepository.list(context).isEmpty())
        }
    }

    @Test fun queryRejectsCardsArchivedAfterRecall() = runBlocking {
        isolated { context ->
            val target = CardRepository.save(context, FloatArray(160), "钥匙在桌上")!!
            CardRepository.update(context, target) { it.put("aiState", "ready").put("category", "note") }
            val card = CardRepository.get(context, target)!!
            val id = CardRepository.save(context, FloatArray(160), "钥匙在哪")!!
            val record = CardRepository.get(context, id)!!
            val draft = JSONObject().put("text", record.text).put("queryCards",
                JSONArray().put(JSONObject().put("id", target).put("revision", card.revision)))
            CardRepository.archive(context, target)
            try { IntakeCommitter.commitIntake(context, record, listOf(draft)); fail("Archived memory cannot answer") }
            catch (_: IllegalStateException) { }
            assertFalse(CardRepository.get(context, id)!!.archived)
        }
    }
}
