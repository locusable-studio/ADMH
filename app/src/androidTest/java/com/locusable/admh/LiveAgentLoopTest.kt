package com.locusable.admh

import android.content.ContextWrapper
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.ai.*
import com.locusable.admh.application.authorization.AuthorizationAgent
import com.locusable.admh.application.conversation.ConversationCoordinator
import com.locusable.admh.application.intake.DraftPreparer
import com.locusable.admh.application.intake.IntakeAgent
import com.locusable.admh.application.intake.IntakeModelRequest
import com.locusable.admh.application.intake.IntakeProtocol
import com.locusable.admh.application.intake.IntakeToolExecutor
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.memory.CardMemoryRepository
import com.locusable.admh.domain.authorization.AuthorizationOutcome
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class LiveAgentLoopTest {
    @Test fun configuredModelsRecallThenUpdateUsingRealConversation() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveAgent") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val base = instrumentation.targetContext
        val general = AiSettings.load(base)
        general.validate(AiProfile.GENERAL)
        val folder = File(base.cacheDir, "live-agent-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getFilesDir() = folder }
        fun report(text: String) { instrumentation.sendStatus(0, Bundle().apply { putString("stream", "LIVE_AGENT $text\n") }) }
        try {
            val targetId = CardRepository.save(context, FloatArray(160), "车停在负一层")!!
            CardRepository.update(context, targetId) { it.put("category", "item").put("aiState", "ready")
                .put("items", JSONArray().put(JSONObject().put("name", "车").put("location", "负一层"))) }
            suspend fun turn(text: String) = withTimeout(if (general.supportsThinking && general.thinkingEnabled) 150_000L else 75_000L) {
                val id = CardRepository.save(context, FloatArray(160), text,
                    conversationHistory = ConversationCoordinator.modelHistory(context).toString())!!
                val record = CardRepository.get(context, id)!!
                val tools = IntakeToolExecutor(context, record)
                val messages = ConversationCoordinator.modelMessages(context, record)
                var calls = 0
                val outcome = IntakeAgent(next = { history ->
                    calls++
                    val request = IntakeModelRequest.request(general, history, record.createdAt, record.zoneId)
                    request.put("instructions", request.getString("instructions") + "\n当前任务的用户原始证据：" + JSONObject.quote(record.text))
                    com.locusable.admh.ai.ResponsesOutput.readCommand(LiveModelProbe.request(general, request))
                }, search = { query -> CardMemoryRepository.search(context, query, id) },
                    read = { CardMemoryRepository.read(context, it) },
                    prepare = { source, draft, memory -> DraftPreparer.prepare(context, record.copy(text = source), draft, memory = memory) },
                     execute = tools::execute, complete = tools::settle,
                    checkpoint = { ConversationCoordinator.checkpoint(context, tools.record, it) }).run(record.text, messages)
                tools.settle(outcome)
                tools.publish()
                report("input=$text calls=$calls result=${ConversationCoordinator.messages(context).lastOrNull()?.text}")
                outcome
            }
            turn("车停在哪儿？")
            assertTrue(ConversationCoordinator.messages(context).last().text.contains("负一层"))
            turn("把刚才那辆车的位置改成负三层")
            assertEquals("负三层", CardRepository.get(context, targetId)!!.items.single().location)
            assertEquals(listOf(targetId), CardRepository.list(context).filter { !it.archived }.map { it.id })
            report("recall_and_context_update=PASS")

            turn("是的")
            turn("确认")
            assertEquals(listOf(targetId), CardRepository.list(context).filter { !it.archived }.map { it.id })
            assertEquals("负三层", CardRepository.get(context, targetId)!!.items.single().location)
            report("short_acknowledgements_do_not_create_cards=PASS")
            LegacyCardFixtures.archive(context, targetId)
            val archivedQuery = turn("我的车现在停哪了？")
            assertTrue(CardRepository.get(context, targetId)!!.archived)
            assertFalse(CardRepository.list(context).any { !it.archived && it.intakeComplete })
            assertTrue(archivedQuery.all { it.optString("aiState") == "needs_confirmation" ||
                (it.has("queryCards") && it.getJSONArray("queryCards").length() == 0) })
            report("archived_card_not_recalled=PASS")

            val proposal = JSONObject().put("source", "归档这两张笔记").put("drafts", JSONArray().put(JSONObject().put("operation", "archive")))
            for ((answer, expected) in listOf("按刚才列出的办" to AuthorizationOutcome.APPROVE,
                "确认的是哪两条？" to AuthorizationOutcome.REVISE, "算了，先不要动" to AuthorizationOutcome.CANCEL)) {
                val history = JSONArray().put(JSONObject().put("role", "user").put("content", "归档这两张笔记"))
                    .put(JSONObject().put("role", "assistant").put("content", "归档两张笔记：旅行安排、购物清单。是否执行？"))
                    .put(JSONObject().put("role", "user").put("content", answer))
                val result = AuthorizationAgent.decide(general, proposal, history)
                assertEquals(answer, expected, result)
                report("authorization=$answer result=$result")
            }
        } finally {
            RecordStorage.database(context).sourceIds().forEach { CardRepository.delete(context, it) }
            ConversationCoordinator.closeConversation(context)
            folder.deleteRecursively()
        }
    }
}
