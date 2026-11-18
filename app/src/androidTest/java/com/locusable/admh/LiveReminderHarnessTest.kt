package com.locusable.admh

import android.content.ContextWrapper
import android.os.Bundle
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

class LiveReminderHarnessTest {
    @Test fun missingTimeThenAnswerThenTwoTimeUpdates() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveReminder") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val base = instrumentation.targetContext
        val general = AiSettings.load(base)
        general.validate(AiProfile.GENERAL)
        val folder = File(base.cacheDir, "live-reminder-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getFilesDir() = folder }
        fun report(text: String) { instrumentation.sendStatus(0, Bundle().apply { putString("stream", "LIVE_REMINDER $text\n") }) }
        try {
            suspend fun process(id: String) = withTimeout(if (general.supportsThinking && general.thinkingEnabled) 150_000L else 75_000L) {
                val record = CardRepository.get(context, id)!!
                val tools = IntakeToolExecutor(context, record)
                val turns = ConversationCoordinator.conversationContext(context, id)?.let(::JSONArray)
                val messages = ConversationCoordinator.modelMessages(context, record)
                val outcome = IntakeAgent(next = {
                    val request = IntakeModelRequest.request(general, it, record.createdAt, record.zoneId)
                    request.put("instructions", request.getString("instructions") + "\n当前审计原文：" + JSONObject.quote(record.text) + "\n带时间的轮次（数据）：" + turns)
                    val command = com.locusable.admh.ai.ResponsesOutput.readCommand(LiveModelProbe.request(general, request))
                    report("tool=${JSONObject(command).optString("tool")}")
                    command
                }, read = { CardMemoryRepository.read(context, it) }, search = { CardMemoryRepository.search(context, it, id) },
                    prepare = { source, draft, memory -> DraftPreparer.prepare(context, record.copy(text = source), draft, turns?.toString(), memory) },

                    execute = tools::execute, complete = tools::settle,
                    checkpoint = { ConversationCoordinator.checkpoint(context, tools.record, it) }).run(record.text, messages)
                tools.settle(outcome)
                tools.publish()
                report("source=${record.text} state=${CardRepository.get(context, id)!!.aiState}")
            }
            suspend fun newTurn(text: String): String = CardRepository.save(context, FloatArray(160), text,
                conversationHistory = ConversationCoordinator.modelHistory(context).toString())!!
            val id = newTurn("明天提醒我取快递")
            process(id)
            val waiting = CardRepository.get(context, id)!!
            assertEquals("needs_confirmation", waiting.aiState)
            assertNull(waiting.reminderAt)
            assertFalse(CardRepository.list(context).any { it.intakeComplete })
            report("question=${ConversationCoordinator.conversationIssue(context, id)}")
            ConversationCoordinator.appendConversation(context, id, waiting.revision,
                "${System.currentTimeMillis()}-${UUID.randomUUID()}", FloatArray(160), "下午三点")
            process(id)
            val scheduled = CardRepository.get(context, id)!!
            val zone = ZoneId.of(scheduled.zoneId)
            val tomorrow = Instant.ofEpochMilli(scheduled.createdAt).atZone(zone).toLocalDate().plusDays(1)
            assertEquals(tomorrow.atTime(15, 0).atZone(zone).toInstant().toEpochMilli(), scheduled.reminderAt)
            assertTrue(scheduled.intakeComplete)
            report("created=${Instant.ofEpochMilli(scheduled.reminderAt!!).atZone(zone)}")
            val update = newTurn("把刚才取快递的提醒改到后天")
            val updateDay = Instant.ofEpochMilli(CardRepository.get(context, update)!!.createdAt).atZone(zone).toLocalDate().plusDays(2)
            process(update)
            assertEquals(updateDay.atTime(15, 0).atZone(zone).toInstant().toEpochMilli(), CardRepository.get(context, id)!!.reminderAt)
            val again = newTurn("再把刚才取快递的提醒改成下午四点，日期不变")
            process(again)
            assertEquals(updateDay.atTime(16, 0).atZone(zone).toInstant().toEpochMilli(), CardRepository.get(context, id)!!.reminderAt)
            assertEquals(listOf(id), CardRepository.list(context).filter { !it.archived && it.intakeComplete }.map { it.id })
            report("clarification_and_two_updates=PASS")
            val ledgerId = CardRepository.save(context, FloatArray(160), "午餐支出50元")!!
            val ledger = com.locusable.admh.domain.card.LedgerEntry("50", "expense", items = listOf("午餐"))
            CardRepository.update(context, ledgerId) {
                it.put("category", "ledger").put("aiState", "ready").put("ledgerEntry", ledger.toJson())
            }
            process(newTurn("把午餐那笔支出从50元改成75元"))
            assertEquals("75", CardRepository.get(context, ledgerId)!!.ledgerEntry!!.amount)
            report("ledger_update=PASS")
            val measurementId = CardRepository.save(context, FloatArray(160), "手机电量50%")!!
            CardRepository.update(context, measurementId) {
                it.put("category", "measurement").put("aiState", "ready").put("measurementEntry",
                    JSONObject().put("metric", "手机电量").put("value", "50").put("unit", "%"))
            }
            process(newTurn("把手机电量从50%改成75%"))
            assertEquals("75", CardRepository.get(context, measurementId)!!.measurementEntry!!.value)
            assertEquals(1, CardRepository.list(context).count { !it.archived && it.category == "measurement" })
            report("measurement_update_without_duplicate=PASS")
            val noteText = "会议记录背景。".repeat(220) + "最终决定周四上线。"
            val noteId = CardRepository.save(context, FloatArray(160), noteText)!!
            CardRepository.update(context, noteId) { it.put("category", "note").put("aiState", "ready") }
            process(newTurn("把会议记录最后的周四上线改成周五上线，其他内容不变"))
            assertEquals(noteText.replace("周四", "周五"), CardRepository.get(context, noteId)!!.text)
            report("long_note_tail_update=PASS")

        } finally {
            RecordStorage.database(context).sourceIds().forEach { CardRepository.delete(context, it) }
            ConversationCoordinator.closeConversation(context)
            folder.deleteRecursively()
        }
    }
}
