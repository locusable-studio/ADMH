package com.locusable.cuip

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.agent.IntakeAgent
import com.locusable.cuip.agent.IntakeVerdict
import com.locusable.cuip.agent.skill.CardMutationSkill
import com.locusable.cuip.agent.skill.MutationInput
import com.locusable.cuip.ai.AiConfig
import com.locusable.cuip.ai.IntakeModelRequest
import com.locusable.cuip.application.conversation.ConversationCoordinator
import com.locusable.cuip.application.intake.IntakeToolExecutor
import com.locusable.cuip.data.CardRepository
import com.locusable.cuip.data.RecordStorage
import com.locusable.cuip.data.memory.CardMemoryRepository
import com.locusable.cuip.domain.card.LedgerEntry
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class AgentRepairTest {
    private suspend fun isolated(block: suspend (Context) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(base.cacheDir, "agent-repair-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getFilesDir() = folder }
        try { block(context) } finally {
            RecordStorage.database(context).sourceIds().forEach { CardRepository.delete(context, it) }
            folder.deleteRecursively()
        }
    }

    private fun entry(text: String) = JSONObject().put("text", text)
        .put("intent", JSONObject().put("mode", "auto").put("category", "auto").put("quote", ""))

    private suspend fun update(context: Context, target: String, source: String, patch: JSONObject, read: Boolean = false) {
        val id = CardRepository.save(context, FloatArray(160), source)!!
        val tools = IntakeToolExecutor(context, CardRepository.get(context, id)!!)
        var step = 0
        val result = IntakeAgent(next = {
            val command = step++
            when {
                command == 0 -> """{"tool":"search","query":""}"""
                command == 1 && read -> JSONObject().put("tool", "read").put("id", target).toString()
                command == (if (read) 2 else 1) -> JSONObject().put("tool", "submit").put("entries", JSONArray().put(
                    entry(source).put("operation", "update").put("memoryId", target).put("reference", source)
                        .put("patch", patch))).toString()
                else -> """{"tool":"complete"}"""
            }
        }, search = { CardMemoryRepository.search(context, it, id) },
            read = { CardMemoryRepository.read(context, it) },
            execute = tools::execute, complete = tools::settle,
            review = { _, _, _ -> IntakeVerdict("complete", "none") }).run(source)
        tools.settle(result)
        assertTrue(tools.committed)
        tools.publish()
    }

    @Test fun ledgerUpdateChangesStoredFieldsAndReportsBeforeAfter() = runBlocking {
        isolated { context ->
            val id = CardRepository.save(context, FloatArray(160), "午餐支出50元")!!
            val before = LedgerEntry("50", "expense", people = listOf("我"), items = listOf("午餐"))
            CardRepository.update(context, id) { it.put("category", "ledger").put("aiState", "ready").put("ledgerEntry", before.toJson()) }
            val memory = CardMemoryRepository.read(context, id)
            assertEquals("50", memory.toJson().getJSONObject("ledgerEntry").getString("amount"))
            assertTrue(runCatching { CardMutationSkill.execute(MutationInput("改为75", "update",
                JSONObject().put("text", "午餐75元"), memory)) }.isFailure)
            update(context, id, "把午餐改为75元", JSONObject().put("ledgerEntry", before.copy(amount = "75").toJson()))
            assertEquals(before.copy(amount = "75"), CardRepository.get(context, id)!!.ledgerEntry)
            val feedback = ConversationCoordinator.messages(context).last().text
            assertTrue(feedback.contains("50.00") && feedback.contains("75.00"))
        }
    }

    @Test fun fullReadAllowsLongNoteTailEditAndRewrite() = runBlocking {
        isolated { context ->
            val text = "会议背景。".repeat(300) + "结论是周四上线。"
            val id = CardRepository.save(context, FloatArray(160), text)!!
            CardRepository.update(context, id) { it.put("category", "note").put("aiState", "ready") }
            assertTrue(CardMemoryRepository.search(context, "", "").single().textTruncated)
            update(context, id, "把结论是周四上线改为结论是周五上线", JSONObject().put("textEdits", JSONArray().put(
                JSONObject().put("before", "结论是周四上线").put("after", "结论是周五上线"))), read = true)
            assertEquals(text.replace("周四", "周五"), CardRepository.get(context, id)!!.text)
            update(context, id, "整篇重写为新的会议纪要", JSONObject().put("text", "新的会议纪要"), read = true)
            assertEquals("新的会议纪要", CardRepository.get(context, id)!!.text)
            CardRepository.update(context, id) { it.put("archived", true) }
            assertTrue(runCatching { CardMemoryRepository.read(context, id) }.isFailure)
        }
    }

    @Test fun queryThenWriteRetainsBothReceiptsInDatabase() = runBlocking {
        isolated { context ->
            val target = CardRepository.save(context, FloatArray(160), "车在负三层")!!
            CardRepository.update(context, target) { it.put("category", "note").put("aiState", "ready") }
            val source = "车在哪，顺便保存今天会议的笔记"
            val id = CardRepository.save(context, FloatArray(160), source)!!
            val tools = IntakeToolExecutor(context, CardRepository.get(context, id)!!)
            val card = CardRepository.get(context, target)!!
            tools.execute(listOf(JSONObject().put("text", source).put("queryCards", JSONArray().put(
                JSONObject().put("id", target).put("revision", card.revision)))))
            val draft = JSONObject().put("text", source).put("category", "note").put("noteText", "今天会议的笔记")
            tools.execute(listOf(draft))
            tools.settle(listOf(draft))
            tools.publish()
            val receipt = RecordStorage.metadata(context, id)!!.getString("executionResult")
            assertTrue(receipt.contains("负三层") && receipt.contains("今天会议的笔记"))
            val feedback = ConversationCoordinator.messages(context).last().text
            assertEquals(1, Regex("负三层").findAll(feedback).count())
            assertTrue(feedback.contains("今天会议的笔记"))
        }
    }

    @Test fun cancelledOperationDoesNotStartWriting() = runBlocking {
        isolated { context ->
            val id = CardRepository.save(context, FloatArray(160), "不要写入")!!
            val tools = IntakeToolExecutor(context, CardRepository.get(context, id)!!)
            val job = launch(start = CoroutineStart.LAZY) {
                currentCoroutineContext().cancel()
                tools.execute(listOf(JSONObject().put("text", "不要写入").put("category", "note")))
            }
            job.start()
            job.join()
            assertFalse(tools.committed)
            assertFalse(CardRepository.get(context, id)!!.intakeComplete)
        }
    }

    @Test fun cancellationAfterDatabaseWriteStillRegistersAndPublishesReceipt() = runBlocking {
        isolated { context ->
            val id = CardRepository.save(context, FloatArray(160), "保存成功不能丢失")!!
            lateinit var job: Job
            val tools = IntakeToolExecutor(context, CardRepository.get(context, id)!!) { record, drafts, observations ->
                val result = com.locusable.cuip.application.intake.IntakeCommitter.commitIntake(
                    context, record, drafts, publishResult = false, observations = observations)
                job.cancel()
                result
            }
            job = launch(start = CoroutineStart.LAZY) {
                try {
                    tools.execute(listOf(JSONObject().put("text", "保存成功不能丢失").put("category", "note")))
                } finally {
                    withContext(NonCancellable) { if (tools.committed) tools.publish() }
                }
            }
            job.start()
            job.join()
            assertTrue(job.isCancelled)
            assertTrue(tools.committed)
            assertTrue(CardRepository.get(context, id)!!.intakeComplete)
            assertTrue(ConversationCoordinator.messages(context).last().text.contains("保存成功不能丢失"))
            assertTrue(RecordStorage.metadata(context, id)!!.getString("executionResult").contains("保存成功不能丢失"))
        }
    }

    @Test fun commandsHaveProviderSchemaIncludingReadAndLedgerMutation() {
        for (url in listOf("https://api.deepseek.com/responses", "https://api.openai.com/v1/responses")) {
            val request = IntakeModelRequest.request(AiConfig(baseUrl = url), JSONArray(), System.currentTimeMillis(), "Asia/Shanghai")
            val format = request.getJSONObject("text").getJSONObject("format")
            assertEquals("json_schema", format.getString("type"))
            val schema = format.getJSONObject("schema")
            assertTrue(schema.toString().contains("ledgerEntry"))
            assertTrue(schema.getJSONObject("properties").getJSONObject("tool").getJSONArray("enum").toString().contains("read"))
        }
        assertFalse(IntakeModelRequest.request(AiConfig(baseUrl = "https://example.com"), JSONArray(), 0, "UTC").has("text"))
    }
}
