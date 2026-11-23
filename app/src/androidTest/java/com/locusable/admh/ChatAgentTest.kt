package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.locusable.admh.agent.RunState
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.ResponsesCompatibility
import com.locusable.admh.application.conversation.ChatAgent
import com.locusable.admh.application.conversation.ChatPreview
import com.locusable.admh.application.conversation.ConversationCoordinator
import com.locusable.admh.application.conversation.ConversationMemoryWorker
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.conversation.ClarificationAnswer
import com.locusable.admh.domain.conversation.QuestionReply
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ChatAgentTest {
    private val config = AiConfig("https://example.test/v1", "test", "scripted", true)

    private suspend fun isolated(block: suspend (Context, CardRecord) -> Unit) {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = File(app.cacheDir, "harness-runner-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getFilesDir() = root
            override fun getNoBackupFilesDir() = File(root, "no-backup").apply { mkdirs() }
        }
        try {
            val id = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "整理项目笔记，不覆盖原始资料", harness = true))
            block(context, checkNotNull(CardRepository.get(context, id)))
        } finally { root.deleteRecursively() }
    }

    private fun response(name: String, arguments: JSONObject): String = JSONObject().put("status", "completed")
        .put("output", JSONArray().put(JSONObject().put("type", "function_call").put("call_id", UUID.randomUUID().toString())
            .put("name", name).put("arguments", arguments.toString()))).toString()

    private fun changes(key: String, vararg values: JSONObject) = JSONObject().put("key", key).put("changes", JSONArray(values.toList()))
    private fun create(content: String) = JSONObject().put("operation", "create").put("content", content)
    private fun lastOutput(request: JSONObject): JSONObject {
        val input = request.getJSONArray("input")
        return (input.length() - 1 downTo 0).map { input.getJSONObject(it) }.first { it.optString("type") == "function_call_output" }
            .let { JSONObject(it.getString("output")) }
    }
    private fun runner(context: Context, source: CardRecord, request: suspend (AiConfig, AiProfile, JSONObject) -> String) =
        ChatAgent(context, source, config, request = request, ready = { true })

    @Test fun taskProgressIsCallableAndAcceptedDecisionsRetainDeduplicatedContext() = runBlocking {
        isolated { context, source ->
            val initial = ConversationMemory.read(context)
            assertTrue(ConversationMemory.replace(context, initial.revision, "偏好先给结论"))
            val progress = JSONObject().put("goal", "整理项目笔记").put("progress", JSONArray().put("已读偏好"))
                .put("remaining", JSONArray().put("给出结论")).put("note_ids", JSONArray())
            var step = 0
            assertEquals(RunState.COMPLETED, runner(context, source) { _, _, body ->
                when (step++) {
                    0 -> {
                        assertTrue(body.getJSONArray("tools").toString().contains("update_task"))
                        response("read_long_term_memory", JSONObject())
                    }
                    1 -> response("update_task", progress)
                    2 -> {
                        assertEquals("ok", lastOutput(body).getString("status"))
                        assertTrue(body.getJSONArray("input").toString().contains("已读偏好"))
                        chatTextResponse("整理完成")
                    }
                    else -> error("Unexpected model request")
                }
            }.run())
            val events = SessionStore.locked(context) { db -> SessionStore.eventsLocked(db, source.agentSessionId) }
            val decisions = (0 until events.length()).map(events::getJSONObject).filter { it.has("responseItems") }
            assertEquals(3, decisions.size)
            val first = decisions[0].getJSONObject("requestContext")
            assertEquals("偏好先给结论", first.getJSONObject("longTermMemory").getString("text"))
            assertEquals(config.model, first.getString("model"))
            assertTrue(first.getString("instructions").isNotBlank())
            assertFalse(first.has("apiKey"))
            assertFalse(decisions[1].has("requestContext"))
            assertEquals(decisions[0].getLong("journal_position"), decisions[1].getLong("requestContextPosition"))
            assertEquals("已读偏好", decisions[2].getJSONObject("requestContext").getJSONObject("task")
                .getJSONArray("progress").getString(0))
            assertFalse(ResponsesCompatibility(config).input(events).toString().contains("requestContextPosition"))
        }
    }

    @Test fun typedQuestionMarkCanStartAndContinueChat() = runBlocking {
        isolated { context, source ->
            assertNull(CardRepository.save(context, floatArrayOf(0f), "？", harness = true))
            val id = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "？", harness = true, typedInput = true))
            val question = checkNotNull(CardRepository.get(context, id))
            assertEquals("？", question.text)
            assertEquals(RunState.WAITING_USER, runner(context, question) { _, _, _ ->
                response("ask_user", JSONObject().put("question", "请补充问题。"))
            }.run())
            val waiting = checkNotNull(CardRepository.get(context, id))
            val turnId = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
            assertNull(ConversationCoordinator.appendConversation(context, id, waiting.revision, turnId, floatArrayOf(0f), "？"))
            assertEquals(id, ConversationCoordinator.appendConversation(context, id, waiting.revision, turnId,
                floatArrayOf(0f), "？", typedInput = true))
            assertEquals("？", ConversationCoordinator.turns(context, checkNotNull(CardRepository.get(context, id))).last().text)
            assertNotEquals(source.id, id)
        }
    }

    @Test fun switchedModelsReplayTextAndToolPairsWithoutForeignReasoning() = runBlocking {
        isolated { context, source ->
            val deepSeek = AiConfig("https://api.deepseek.com", "test", "deepseek-flash", true)
            val openAi = AiConfig("https://api.openai.com/v1", "test", "gpt-6-luna", true)
            assertEquals("https://api.deepseek.com/responses", deepSeek.endpoint())
            var step = 0
            val first = ChatAgent(context, source, deepSeek, ready = { true }, request = { _, _, body ->
                if (step++ == 0) {
                    val result = JSONObject(response("read_long_term_memory", JSONObject()))
                    val output = result.getJSONArray("output")
                    output.getJSONObject(0).put("id", "fc_native").put("status", "completed")
                    output.put(JSONObject().put("type", "reasoning").put("id", "rs_native")
                        .put("status", "completed").put("encrypted_content", "provider-state").put("summary", JSONArray()))
                    result.toString()
                } else {
                    assertTrue(body.getJSONArray("input").toString().contains("provider-state"))
                    chatTextResponse("已读取")
                }
            })
            assertEquals(RunState.COMPLETED, first.run())
            val history = SessionStore.locked(context) { db -> SessionStore.eventsLocked(db, source.agentSessionId) }
            val wire = ResponsesCompatibility(openAi).input(history)
            val items = List(wire.length(), wire::getJSONObject)
            assertFalse(wire.toString().contains("provider-state"))
            assertTrue(history.toString().contains("provider-state"))
            assertTrue(items.any { it.optString("content") == "已读取" })
            val tool = items.first { it.optString("name") == "read_long_term_memory" }
            assertFalse(tool.has("id"))
            assertFalse(tool.has("status"))
            assertTrue(items.any { it.optString("type") == "function_call_output" && it.optString("call_id") == tool.getString("call_id") })
            val otherDeepSeekModel = AiConfig("https://api.deepseek.com", "test", "deepseek-v4-pro")
            assertFalse(ResponsesCompatibility(otherDeepSeekModel).input(history).toString().contains("provider-state"))
        }
    }

    @Test fun streamedReasoningStaysVisibleAcrossToolCalls() = runBlocking {
        isolated { context, source ->
            com.locusable.admh.data.settings.ChatReasoningPreferences.setEnabled(context, true)
            var step = 0
            val agent = ChatAgent(context, source, config, ready = { true }, requestStreaming = { _, _, _, onReasoning, onText ->
                when (step++) {
                    0 -> {
                        checkNotNull(onReasoning)(JSONObject().put("delta", "先查当前设置"))
                        onText("临时正文")
                        response("read_long_term_memory", JSONObject())
                    }
                    1 -> {
                        val previous = ChatPreview.observe(context).first().single()
                        assertEquals("先查当前设置", previous.reasoningSummary)
                        assertEquals("", previous.text)
                        assertEquals("read_long_term_memory", previous.toolSteps.single().name)
                        assertEquals("completed", previous.toolSteps.single().status)
                        checkNotNull(onReasoning)(JSONObject().put("delta", "已核对设置"))
                        response("read_long_term_memory", JSONObject())
                    }
                    2 -> {
                        assertEquals("先查当前设置\n\n已核对设置", ChatPreview.observe(context).first().single().reasoningSummary)
                        chatTextResponse("已完成")
                    }
                    else -> error("Unexpected model request")
                }
            })
            assertEquals(RunState.COMPLETED, agent.run())
            assertTrue(ChatPreview.observe(context).first().isEmpty())
            val history = SessionStore.locked(context) { db ->
                com.locusable.admh.data.session.ConversationHistory.page(db, source.agentSessionId)
            }
            assertEquals("先查当前设置\n\n已核对设置", history.messages.last().reasoningSummary)
            assertEquals(listOf("completed", "completed"), history.messages.last().toolSteps.map { it.status })
            assertEquals(listOf("先查当前设置".length, "先查当前设置\n\n已核对设置".length),
                history.messages.last().toolSteps.map { it.reasoningOffset })
            assertEquals("${source.id}:${source.revision}", history.messages.last().processId)
        }
    }

    @Test fun assistantManagesVocabularyAndWaitsForDeleteApproval() = runBlocking {
        isolated { context, source ->
            val toDelete = List(99) { "词条${it + 1}" } + "项目甲"
            val retained = "保留词条"
            val vocabulary = com.locusable.admh.data.settings.CustomVocabulary
            assertTrue(vocabulary.save(context, (toDelete.dropLast(1) + retained).joinToString("\n")))
            fun change(list: String, operation: String, term: String, newTerm: String? = null, color: String? = null) =
                response("change_vocabulary", JSONObject().put("vocabulary", list).put("operation", operation)
                    .put("term", term).put("new_term", newTerm).put("color", color))
            var step = 0
            val state = runner(context, source) { _, _, request ->
                when (step++) {
                    0 -> change("custom", "create", "项目甲")
                    1 -> change("highlight", "create", "项目甲", color = "BLUE")
                    2 -> change("highlight", "edit", "项目甲", newTerm = "项目乙", color = "GREEN")
                    3 -> response("search_vocabulary", JSONObject().put("vocabulary", "highlight").put("query", "乙"))
                    4 -> {
                        val match = lastOutput(request).getJSONArray("terms").getJSONObject(0)
                        assertEquals("项目乙", match.getString("term"))
                        assertEquals("GREEN", match.getString("color"))
                        response("change_vocabulary", JSONObject().put("vocabulary", "custom")
                            .put("operation", "delete").put("terms", JSONArray(toDelete)))
                    }
                    else -> error("Deleting a term should wait for approval")
                }
            }.run()
            assertEquals(RunState.WAITING_USER, state)
            assertEquals((toDelete + retained).toSet(), vocabulary.words(vocabulary.load(context)).toSet())
            val waiting = checkNotNull(CardRepository.get(context, source.id))
            val approval = checkNotNull(ConversationCoordinator.operationApproval(context, waiting))
            assertEquals(100, approval.changes.size)
            assertTrue(approval.changes.last().contains("项目甲"))
            assertEquals(source.id, ConversationCoordinator.appendConversation(context, source.id, waiting.revision,
                "${System.currentTimeMillis()}-${UUID.randomUUID()}", floatArrayOf(0f), "执行",
                ClarificationAnswer(approval.id, selected = true, approve = true)))
            val pending = checkNotNull(CardRepository.get(context, source.id))
            assertEquals(RunState.COMPLETED, runner(context, pending) { _, _, request ->
                assertEquals("deleted", lastOutput(request).getString("status"))
                assertEquals(100, lastOutput(request).getInt("count"))
                chatTextResponse("已删除词汇")
            }.run())
            assertEquals(retained, vocabulary.load(context))
            assertEquals(mapOf("项目乙" to "GREEN"), com.locusable.admh.data.settings.HighlightVocabulary.load(context))
        }
    }

    @Test fun rejectedLongTermMemoryBatchKeepsCursorUntilExplicitRetry() = runBlocking {
        isolated { context, source ->
            suspend fun close(record: CardRecord) {
                assertEquals(RunState.COMPLETED, runner(context, record) { _, _, _ ->
                    chatTextResponse("已处理")
                }.run())
                ConversationCoordinator.closeConversation(context)
            }
            close(source)
            val id = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "后续会话", harness = true))
            close(checkNotNull(CardRepository.get(context, id)))
            val through = SessionStore.locked(context, ConversationMemory::latestPosition)
            val base = ConversationMemory.read(context)
            repeat(2) {
                assertTrue(runCatching {
                    ConversationMemoryWorker.extract(context, through, config) { _, _, _ ->
                        """{"status":"incomplete","output":[]}"""
                    }
                }.isFailure)
            }
            assertEquals(base, ConversationMemory.read(context))

            var requests = 0
            ConversationMemoryWorker.extract(context, through, config) { _, _, _ ->
                requests++
                """{"status":"incomplete","output":[]}"""
            }
            assertEquals(1, requests)
            assertTrue(ConversationMemory.blocked(context))
            assertEquals(base, ConversationMemory.read(context))
            ConversationMemoryWorker.extract(context, through, config) { _, _, _ ->
                error("A blocked checkpoint must not repeatedly call the model")
            }
            ConversationMemory.resetRejections(context)
            ConversationMemoryWorker.extract(context, through, config) { _, _, request ->
                val data = JSONObject(request.getJSONArray("input").getJSONObject(0).getString("content"))
                assertTrue(data.getString("transcript").contains(source.text))
                assertTrue(data.getString("transcript").contains("后续会话"))
                response("extract_conversation_memory", JSONObject().put("entries", JSONArray()))
            }
            assertEquals(through, ConversationMemory.read(context).through)
        }
    }

    @Test fun explicitPreferenceSavesToLongTermMemoryWithoutCreatingARecollection() = runBlocking {
        isolated { context, source ->
            val memory = "整理项目笔记时保留原始资料"
            val base = ConversationMemory.read(context)
            assertTrue(ConversationMemory.replace(context, base.revision, "旧整理规则"))
            var revision = 0L
            fun arguments(text: String) = JSONObject().put("revision", revision)
                .put("text", text).put("evidence", "不覆盖原始资料")
            var step = 0
            assertEquals(RunState.COMPLETED, runner(context, source) { _, _, request ->
                when (step++) {
                    0 -> response("read_long_term_memory", JSONObject())
                    1 -> {
                        val snapshot = lastOutput(request)
                        assertEquals("旧整理规则", snapshot.getString("text"))
                        revision = snapshot.getLong("revision")
                        response("remember_preference", arguments("字".repeat(501)))
                    }
                    2 -> {
                        assertEquals("error", lastOutput(request).getString("status"))
                        response("remember_preference", arguments(memory))
                    }
                    else -> {
                        assertEquals("saved", lastOutput(request).getString("status"))
                        chatTextResponse("已保存到长期记忆。")
                    }
                }
            }.run())
            assertEquals(memory, ConversationMemory.read(context).text)
            assertTrue(CardRepository.list(context).none { it.id != source.id && it.category == "note" })
        }
    }

    @Test fun backgroundMemoryConsolidationRebasesOnConcurrentEdits() = runBlocking {
        isolated { context, source ->
            fun extraction(request: JSONObject, quote: String, memory: String): String {
                val input = request.getJSONArray("input")
                val transcript = JSONObject(input.getJSONObject(0).getString("content")).getString("transcript")
                assertTrue(transcript.contains(quote))
                assertTrue(transcript.contains("ASSISTANT: 知道了"))
                assertEquals(2048, request.getInt("max_output_tokens"))
                return response("extract_conversation_memory", JSONObject().put("entries", JSONArray()
                    .put(JSONObject().put("description", "边缘资料").put("body", "不应写入").put("importance", 3))
                    .put(JSONObject().put("description", "寒暄").put("body", "你好呀,吃了吗").put("importance", 8))
                    .put(JSONObject().put("description", memory).put("body", memory).put("type", "feedback").put("evidence", quote))))
            }
            assertEquals(RunState.COMPLETED, runner(context, source) { _, _, _ ->
                chatTextResponse("知道了")
            }.run())
            val through = SessionStore.locked(context, ConversationMemory::latestPosition)
            ConversationMemoryWorker.extract(context, through, config) { _, _, _ ->
                error("An open conversation must not be extracted")
            }
            ConversationCoordinator.closeConversation(context)
            ConversationMemoryWorker.extract(context, through, config) { _, _, request ->
                val data = JSONObject(request.getJSONArray("input").getJSONObject(0).getString("content"))
                if (data.has("transcript")) extraction(request, "不覆盖原始资料", "整理资料时保留原文")
                else {
                    assertEquals(1, data.getJSONArray("newMemories").length())
                    response("consolidate_conversation_memory", JSONObject().put("text", "整理资料时保留原文"))
                }
            }
            assertEquals("整理资料时保留原文", ConversationMemory.read(context).text)

            val id = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "今后先写结论", harness = true))
            assertEquals(RunState.COMPLETED, runner(context, checkNotNull(CardRepository.get(context, id))) { _, _, request ->
                val input = request.getJSONArray("input")
                assertEquals("整理资料时保留原文",
                    JSONObject(input.getJSONObject(0).getString("content")).getString("longTermMemory"))
                chatTextResponse("知道了")
            }.run())
            val next = SessionStore.locked(context, ConversationMemory::latestPosition)
            ConversationCoordinator.closeConversation(context)
            var merges = 0
            ConversationMemoryWorker.extract(context, next, config) { _, _, request ->
                val data = JSONObject(request.getJSONArray("input").getJSONObject(0).getString("content"))
                if (data.has("transcript")) extraction(request, "今后先写结论", "先写结论")
                else when (++merges) {
                    1 -> {
                        assertTrue(ConversationMemory.replace(context, ConversationMemory.read(context).revision, "手动偏好：先写摘要"))
                        response("consolidate_conversation_memory", JSONObject().put("text", "过时的整理稿"))
                    }
                    else -> {
                        assertEquals("手动偏好：先写摘要", data.getString("existingMemory"))
                        response("consolidate_conversation_memory", JSONObject().put("text", "先写结论"))
                    }
                }
            }
            assertEquals(2, merges)
            assertEquals("先写结论", ConversationMemory.read(context).text)
            ConversationMemoryWorker.extract(context, next, config) { _, _, _ ->
                error("The completed batch must not run again")
            }
        }
    }

    @Test fun clarificationBatchReturnsSelectedCustomAndSkippedAnswersToTheSameRun() = runBlocking {
        isolated { context, source ->
            val batch = JSONArray()
                .put(JSONObject().put("question", "包含哪些资料？").put("detail", "可多选")
                    .put("options", JSONArray(listOf("方案", "预算", "会议纪要"))).put("multiple", true))
                .put(JSONObject().put("question", "标题是什么？"))
            assertEquals(RunState.WAITING_USER, runner(context, source) { _, _, _ ->
                response("ask_user", JSONObject().put("questions", batch))
            }.run())
            val waiting = checkNotNull(CardRepository.get(context, source.id))
            val prompt = checkNotNull(ConversationCoordinator.clarification(context, waiting))
            assertEquals("可多选", prompt.questions.first().detail)
            val waitingRun = SessionStore.locked(context) { db -> checkNotNull(SessionStore.findLocked(db, source.id)) }
            suspend fun answer(replies: List<QuestionReply>) = ConversationCoordinator.appendConversation(
                context, source.id, waiting.revision, "${System.currentTimeMillis()}-${UUID.randomUUID()}",
                floatArrayOf(0f), "方案、预算、进度；跳过标题", ClarificationAnswer(prompt.id, selected = false, replies = replies))
            assertNull(answer(listOf(QuestionReply(listOf("无效选项")), QuestionReply(skipped = true))))
            assertEquals(source.id, answer(listOf(QuestionReply(listOf("方案", "预算"), "进度"), QuestionReply(skipped = true))))
            val pending = checkNotNull(CardRepository.get(context, source.id))
            val answerText = ConversationCoordinator.sessionPage(context, pending, null, null).messages.last().text
            assertTrue(answerText.contains("包含哪些资料？\n可多选\n• 方案\n• 预算\n• 会议纪要"))
            assertTrue(answerText.contains("方案\n预算\n进度"))
            assertTrue(answerText.contains("标题是什么？"))
            assertEquals(RunState.COMPLETED, runner(context, checkNotNull(CardRepository.get(context, source.id))) { _, _, request ->
                val input = request.getJSONArray("input")
                val user = (0 until input.length()).map(input::getJSONObject).last { it.optString("role") == "user" }
                val answer = JSONObject(user.getString("content")).getJSONObject("clarificationAnswer")
                assertEquals(prompt.id, answer.getString("questionId"))
                val replies = answer.getJSONArray("answers")
                assertEquals(JSONArray(listOf("方案", "预算")).toString(), replies.getJSONObject(0).getJSONArray("selected").toString())
                assertEquals("进度", replies.getJSONObject(0).getString("custom"))
                assertTrue(replies.getJSONObject(1).getBoolean("skipped"))
                chatTextResponse("已继续")
            }.run())
            val history = ConversationCoordinator.sessionPage(context, null, null, null).messages
            assertEquals(answerText, history.last { it.fromUser }.text)
            assertEquals("已继续", history.last().text)
            assertEquals(waitingRun.id, SessionStore.locked(context) { db -> SessionStore.findLocked(db, source.id)?.id })
        }
    }

    @Test fun clarificationOptionResumesTheOriginalRunAndRejectsStaleSelection() = runBlocking {
        isolated { context, source ->
            val options = listOf("项目甲", "项目乙")
            val state = runner(context, source) { _, _, _ ->
                response("ask_user", JSONObject().put("question", "你想整理哪个项目？")
                    .put("options", JSONArray(options)))
            }.run()
            assertEquals(RunState.WAITING_USER, state)
            val waiting = checkNotNull(CardRepository.get(context, source.id))
            val question = checkNotNull(ConversationCoordinator.clarification(context, waiting))
            assertEquals(options, question.options)
            val waitingRun = SessionStore.locked(context) { db -> checkNotNull(SessionStore.findLocked(db, source.id)) }

            suspend fun select(option: String) = ConversationCoordinator.appendConversation(context, source.id,
                waiting.revision, "${System.currentTimeMillis()}-${UUID.randomUUID()}", floatArrayOf(0f), option,
                answer = ClarificationAnswer(question.id, selected = true))

            assertNull(select("其他项目"))
            assertEquals(source.id, select("项目乙"))
            assertNull(select("项目甲"))
            val pending = checkNotNull(CardRepository.get(context, source.id))
            assertNull(ConversationCoordinator.clarification(context, pending))
            val nextQuestion = runner(context, pending) { _, _, request ->
                val input = request.getJSONArray("input")
                val replies = List(input.length()) { input.getJSONObject(it) }.filter { it.optString("role") == "user" }
                val answer = JSONObject(replies.last().getString("content")).getJSONObject("clarificationAnswer")
                assertEquals(question.id, answer.getString("questionId"))
                assertEquals("项目乙", answer.getString("selected"))
                response("ask_user", JSONObject().put("question", "要整理哪个时间段？"))
            }.run()
            assertEquals(RunState.WAITING_USER, nextQuestion)
            val waitingAgain = checkNotNull(CardRepository.get(context, source.id))
            val timeQuestion = checkNotNull(ConversationCoordinator.clarification(context, waitingAgain))
            assertTrue(timeQuestion.options.isEmpty())
            suspend fun typeAnswer(questionId: String) = ConversationCoordinator.appendConversation(context, source.id,
                waitingAgain.revision, "${System.currentTimeMillis()}-${UUID.randomUUID()}", floatArrayOf(0f), "上周",
                answer = ClarificationAnswer(questionId, selected = false))
            assertNull(typeAnswer(question.id))
            assertEquals(source.id, typeAnswer(timeQuestion.id))
            val result = runner(context, checkNotNull(CardRepository.get(context, source.id))) { _, _, request ->
                val input = request.getJSONArray("input")
                val user = List(input.length()) { input.getJSONObject(it) }.last { it.optString("role") == "user" }
                val answer = JSONObject(user.getString("content")).getJSONObject("clarificationAnswer")
                assertEquals(timeQuestion.id, answer.getString("questionId"))
                assertEquals("上周", answer.getString("custom"))
                chatTextResponse("已继续整理项目乙。")
            }.run()
            assertEquals(RunState.COMPLETED, result)
            val completed = SessionStore.locked(context) { db -> checkNotNull(SessionStore.findLocked(db, source.id)) }
            assertEquals(waitingRun.id, completed.id)
        }
    }

    @Test fun modelCanCreateReadRewriteAndFinishInOneDurableRun() = runBlocking {
        isolated { context, source ->
            var step = 0
            var id = ""
            val result = runner(context, source) { _, _, request -> when (step++) {
                0 -> response("apply_changes", changes("capture", create("项目范围待定，预算下周确认。")))
                1 -> {
                    id = lastOutput(request).getJSONArray("notes").getJSONObject(0).getString("id")
                    response("read_note", JSONObject().put("id", id))
                }
                2 -> {
                    val note = lastOutput(request)
                    response("apply_changes", changes("organize", JSONObject().put("operation", "edit").put("id", id)
                        .put("revision", note.getInt("revision")).put("content", "## 项目进展\n- 范围：待定\n- 预算：下周确认")
                        .put("title", "项目进展").put("tags", JSONArray(listOf("项目"))).put("sources", JSONArray(listOf(id)))))
                }
                else -> chatTextResponse("已整理项目笔记。")
            } }.run()
            assertEquals(RunState.COMPLETED, result)
            val notes = CardRepository.list(context)
            assertEquals(1, notes.size)
            assertEquals(id, notes.single().id)
            assertNotEquals(source.id, id)
            assertEquals("项目进展", notes.single().title)
            assertEquals(listOf("项目"), notes.single().tags)
            assertTrue(notes.single().text.startsWith("## 项目进展"))
            assertTrue(ConversationCoordinator.sessionMessages(context).any { it.text == "已整理项目笔记。" })
        }
    }

    @Test fun reminderToolRequiresDateTimeSkillThenSchedulesTodo() = runBlocking {
        isolated { context, source ->
            val time = java.time.OffsetDateTime.now().plusHours(1).withNano(0)
            var step = 0
            lateinit var id: String
            lateinit var reminder: JSONObject
            val result = runner(context, source) { _, _, request -> when (step++) {
                0 -> {
                    val data = JSONObject().put("content", "提交报告").put("due_at", JSONObject.NULL)
                        .put("time_complete", false).put("needs_confirmation", true)
                    response("apply_changes", changes("create", JSONObject().put("operation", "create")
                        .put("structured", JSONObject().put("category", "todo").put("data", data))))
                }
                1 -> {
                    id = lastOutput(request).getJSONArray("notes").getJSONObject(0).getString("id")
                    response("read_note", JSONObject().put("id", id))
                }
                2 -> {
                    reminder = JSONObject().put("key", "schedule-report").put("id", id)
                        .put("revision", lastOutput(request).getInt("revision")).put("reminderTime", time.toString())
                    response("set_reminder", reminder)
                }
                3 -> {
                    assertTrue(lastOutput(request).toString().contains("resolve_datetime"))
                    response("skill", JSONObject().put("name", "resolve_datetime"))
                }
                4 -> {
                    assertEquals("resolve_datetime", lastOutput(request).getString("name"))
                    response("set_reminder", reminder)
                }
                else -> {
                    assertEquals("committed", lastOutput(request).getString("status"))
                    chatTextResponse("已设置提醒。")
                }
            } }.run()
            assertEquals(RunState.COMPLETED, result)
            val saved = checkNotNull(CardRepository.get(context, id))
            assertEquals("scheduled", saved.reminderState)
            assertEquals(time.toInstant().toEpochMilli(), saved.reminderAt)
        }
    }

    @Test fun retryingAnEditReturnsItsReceiptBeforeCheckingTheOldRevision() = runBlocking {
        isolated { context, source ->
            var step = 0
            var id = ""
            var changeId = ""
            lateinit var edit: JSONObject
            val result = runner(context, source) { _, _, request -> when (step++) {
                0 -> response("apply_changes", changes("create", create("第一版")))
                1 -> {
                    id = lastOutput(request).getJSONArray("notes").getJSONObject(0).getString("id")
                    response("read_note", JSONObject().put("id", id))
                }
                2 -> {
                    edit = changes("edit", JSONObject().put("operation", "edit").put("id", id)
                        .put("revision", lastOutput(request).getInt("revision")).put("content", "第二版"))
                    response("apply_changes", edit)
                }
                3 -> {
                    changeId = lastOutput(request).getString("change_id")
                    response("apply_changes", edit)
                }
                4 -> {
                    assertEquals("already_applied", lastOutput(request).getString("status"))
                    assertEquals(changeId, lastOutput(request).getString("change_id"))
                    val different = JSONObject(edit.toString())
                    different.getJSONArray("changes").getJSONObject(0).put("content", "不能复用标识覆盖")
                    response("apply_changes", different)
                }
                else -> {
                    assertEquals("error", lastOutput(request).getString("status"))
                    chatTextResponse("已完成")
                }
            } }.run()
            assertEquals(RunState.COMPLETED, result)
            assertEquals("第二版", CardRepository.get(context, id)?.text)
            assertEquals(1, CardRepository.get(context, id)?.revision)
        }
    }

    @Test fun networkFailureMarksFailedAndFreshInputContinuesWithoutDuplicatingTheNote() = runBlocking {
        isolated { context, source ->
            var step = 0
            assertEquals(RunState.FAILED, runner(context, source) { _, _, _ ->
                if (step++ == 0) response("apply_changes", changes("capture", create("初稿"))) else throw IOException("offline")
            }.run())
            val note = CardRepository.list(context).single { it.intakeComplete }
            assertNull(ConversationCoordinator.conversation(context))
            val resumedId = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "继续整理", harness = true))
            val resumed = checkNotNull(CardRepository.get(context, resumedId))
            step = 0
            assertEquals(RunState.COMPLETED, runner(context, resumed) { _, _, request -> when (step++) {
                0 -> {
                    assertTrue(request.toString().contains("capture"))
                    assertTrue(request.toString().contains("继续整理"))
                    response("read_note", JSONObject().put("id", note.id))
                }
                1 -> response("apply_changes", changes("revise", JSONObject().put("operation", "edit").put("id", note.id)
                    .put("revision", lastOutput(request).getInt("revision")).put("content", "整理后的初稿")))
                else -> chatTextResponse("已续办完成")
            } }.run())
            assertEquals(1, CardRepository.list(context).count { it.intakeComplete })
            assertEquals("整理后的初稿", CardRepository.get(context, note.id)?.text)
        }
    }

    @Test fun startingVoiceInputInvalidatesAnInFlightModelResponse() = runBlocking {
        isolated { context, source ->
            var interrupted: CardRecord? = null
            val error = runCatching {
                runner(context, source) { _, _, _ ->
                    interrupted = SessionStore.interruptForInput(context, source)
                    response("apply_changes", changes("stale", create("旧模型不应写入")))
                }.run()
            }.exceptionOrNull()
            assertTrue(error is CancellationException)
            assertNotNull(interrupted)
            assertFalse(CardRepository.list(context).any { it.intakeComplete })
            assertTrue(SessionStore.resumeInterruptedInput(context, source.id, interrupted!!.revision))
            var step = 0
            assertEquals(RunState.COMPLETED, runner(context, checkNotNull(CardRepository.get(context, source.id))) { _, _, _ ->
                if (step++ == 0) response("apply_changes", changes("fresh", create("新任务内容")))
                else chatTextResponse("已完成")
            }.run())
            assertEquals(1, CardRepository.list(context).count { it.text == "新任务内容" })
        }
    }

    @Test fun duplicateWorkersCannotStartTwoModelLoopsForTheSameInput() = runBlocking {
        isolated { context, source ->
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var requests = 0
            val first = async {
                runner(context, source) { _, _, _ ->
                    requests++
                    entered.complete(Unit)
                    release.await()
                    chatTextResponse("完成")
                }.run()
            }
            entered.await()
            val second = async {
                runCatching { runner(context, source) { _, _, _ ->
                    requests++
                    error("duplicate runner must not request the model")
                }.run() }.exceptionOrNull()
            }
            yield()
            assertEquals(1, requests)
            release.complete(Unit)
            assertEquals(RunState.COMPLETED, first.await())
            assertTrue(second.await() is CancellationException)
            assertEquals(1, requests)
        }
    }

    @Test fun malformedWriteParametersBecomeToolErrorsWithoutChangingNotes() = runBlocking {
        isolated { context, source ->
            var step = 0
            val result = runner(context, source) { _, _, request ->
                if (step++ == 0) response("apply_changes", changes("invalid", create("不应保存").put("title", 123)))
                else {
                    assertEquals("error", lastOutput(request).getString("status"))
                    chatTextResponse("参数无效，未保存")
                }
            }.run()
            assertEquals(RunState.COMPLETED, result)
            assertTrue(CardRepository.list(context).isEmpty())
        }
    }

}
