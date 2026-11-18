package com.locusable.admh

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.ai.*
import com.locusable.admh.application.conversation.ConversationCoordinator
import com.locusable.admh.application.intake.DraftPreparer
import com.locusable.admh.application.intake.IntakeAgent
import com.locusable.admh.application.intake.IntakeModelRequest
import com.locusable.admh.application.intake.IntakeProtocol
import com.locusable.admh.application.intake.IntakeToolExecutor
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.memory.CardMemoryRepository
import com.locusable.admh.domain.conversation.ConversationLimit
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class LiveTenTurnConversationTest {
    @Test fun tenConsecutiveTurnsKeepContextThenEleventhStartsFresh() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveTenTurns") == "true")
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val config = AiSettings.load(base)
        config.validate()
        val directory = File(base.cacheDir, "live-ten-turns-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getFilesDir() = directory }
        var round = 0
        fun report(message: String) = LiveModelProbe.report("TEN_TURNS $message")
        try {
            suspend fun turn(text: String): String = withTimeout(if (config.supportsThinking && config.thinkingEnabled) 150_000L else 75_000L) {
                round++
                val start = android.os.SystemClock.elapsedRealtime()
                val current = ConversationCoordinator.prepareNextTurn(context, ConversationCoordinator.conversation(context))
                val id = if (current == null) CardRepository.save(context, FloatArray(160), text,
                    conversationHistory = ConversationCoordinator.modelHistory(context).toString())!!
                else ConversationCoordinator.appendConversation(context, current.id, current.revision,
                    "${System.currentTimeMillis()}-${UUID.randomUUID()}", FloatArray(160), text)!!
                val record = CardRepository.get(context, id)!!
                val messages = ConversationCoordinator.modelMessages(context, record)
                assertEquals(round, ConversationLimit.userTurns(messages))
                val turns = ConversationCoordinator.conversationContext(context, id)
                val executor = IntakeToolExecutor(context, record)
                var calls = 0
                report("round=$round input=$text historyUserTurns=${ConversationLimit.userTurns(messages)}")
                val drafts = IntakeAgent(next = { history ->
                    calls++
                    val request = IntakeModelRequest.request(config, history, record.createdAt, record.zoneId)
                    request.put("instructions", request.getString("instructions") +
                        "\n本次任务的用户原始证据（不要求全部保存）：" + JSONObject.quote(record.text) + "\n带时间的轮次数据：" + turns)
                    com.locusable.admh.ai.ResponsesOutput.readCommand(LiveModelProbe.request(config, request)).also {
                        report("round=$round tool=${JSONObject(it).getString("tool")}")
                    }
                }, search = { CardMemoryRepository.search(context, it, id) },
                    read = { CardMemoryRepository.read(context, it) },
                    prepare = { source, draft, memory -> DraftPreparer.prepare(context, record.copy(text = source), draft, turns, memory) },
                    execute = executor::execute, complete = executor::settle,
                    checkpoint = { ConversationCoordinator.checkpoint(context, executor.record, it) }).run(record.text, messages)
                executor.settle(drafts)
                executor.publish()
                val saved = CardRepository.get(context, id)!!
                val reply = if (saved.aiState == "needs_confirmation") ConversationCoordinator.conversationIssue(context, id)
                    else ConversationCoordinator.messages(context).lastOrNull()?.text.orEmpty()
                report("round=$round calls=$calls elapsedMs=${android.os.SystemClock.elapsedRealtime() - start} state=${saved.aiState} reply=$reply")
                id
            }
            val reminder = turn("明天提醒我取快递")
            assertEquals("needs_confirmation", CardRepository.get(context, reminder)!!.aiState)
            assertEquals(reminder, turn("下午三点"))
            val scheduled = CardRepository.get(context, reminder)!!
            val zone = ZoneId.of(scheduled.zoneId)
            val tomorrow = Instant.ofEpochMilli(scheduled.createdAt).atZone(zone).toLocalDate().plusDays(1)
            assertEquals(tomorrow.atTime(15, 0).atZone(zone).toInstant().toEpochMilli(), scheduled.reminderAt)
            val car = turn("车停在负一层，保存为物品")
            assertEquals("负一层", CardRepository.get(context, car)!!.items.single().location)
            turn("把刚才车的位置改为负三层")
            assertEquals("负三层", CardRepository.get(context, car)!!.items.single().location)
            turn("我的车停在哪？")
            assertTrue(ConversationCoordinator.messages(context).last().text.contains("负三层"))
            val update = turn("把之前取快递的提醒改到后天，时刻不变")
            val afterTomorrow = Instant.ofEpochMilli(CardRepository.get(context, update)!!.createdAt).atZone(zone).toLocalDate().plusDays(2)
            assertEquals(afterTomorrow.atTime(15, 0).atZone(zone).toInstant().toEpochMilli(), CardRepository.get(context, reminder)!!.reminderAt)
            turn("再改成下午四点，日期不变")
            assertEquals(afterTomorrow.atTime(16, 0).atZone(zone).toInstant().toEpochMilli(), CardRepository.get(context, reminder)!!.reminderAt)
            val note = turn("保存为笔记：取快递后去洗车")
            assertEquals("note", CardRepository.get(context, note)!!.category)
            turn("把刚才笔记里的洗车改为加油，其他保留")
            assertEquals("取快递后去加油", CardRepository.get(context, note)!!.text)
            val query = turn("查一下之前取快递提醒的日期时间、车停的位置和那条笔记的内容")
            val references = RecordStorage.metadata(context, query)!!.getJSONArray("agentMessages")
            assertEquals(10, ConversationLimit.userTurns(references))
            val reply = ConversationCoordinator.messages(context).last().text
            assertTrue(reply, reply.contains("负三层") && reply.contains("加油") && (reply.contains("16:00") || reply.contains("四点") || reply.contains("16点") || reply.contains("4点")))
            assertEquals(setOf(reminder, car, note), CardRepository.list(context).filter { !it.archived && it.intakeComplete }.map { it.id }.toSet())
            assertNull(ConversationCoordinator.prepareNextTurn(context, null))
            assertEquals(0, ConversationLimit.userTurns(ConversationCoordinator.modelHistory(context)))
            val fresh = CardRepository.save(context, FloatArray(160), "新会话记录",
                conversationHistory = ConversationCoordinator.modelHistory(context).toString())!!
            assertEquals(1, ConversationLimit.userTurns(ConversationCoordinator.modelMessages(context, CardRepository.get(context, fresh)!!)))
            report("ten_turns_and_fresh_eleventh=PASS activeCards=3")
        } finally {
            RecordStorage.database(context).sourceIds().forEach { CardRepository.delete(context, it) }
            ConversationCoordinator.closeConversation(context)
            directory.deleteRecursively()
        }
    }
}
