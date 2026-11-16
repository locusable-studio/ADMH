package com.locusable.cuip

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.locusable.cuip.agent.RunState
import com.locusable.cuip.ai.AiConfig
import com.locusable.cuip.ai.AiProfile
import com.locusable.cuip.application.conversation.ConversationCoordinator
import com.locusable.cuip.application.harness.NoteHarnessRunner
import com.locusable.cuip.data.CardRepository
import com.locusable.cuip.data.harness.HarnessStore
import com.locusable.cuip.domain.card.CardRecord
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NoteHarnessRunnerTest {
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
        NoteHarnessRunner(context, source, config, request = request, ready = { true })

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
                else -> response("finish", JSONObject().put("message", "已整理项目笔记。"))
            } }.run()
            assertEquals(RunState.COMPLETED, result)
            val notes = CardRepository.list(context)
            assertEquals(1, notes.size)
            assertEquals(id, notes.single().id)
            assertNotEquals(source.id, id)
            assertEquals("项目进展", notes.single().title)
            assertEquals(listOf("项目"), notes.single().tags)
            assertTrue(notes.single().text.startsWith("## 项目进展"))
            assertTrue(ConversationCoordinator.harnessMessages(context).any { it.text == "已整理项目笔记。" })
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
                    response("finish", JSONObject().put("message", "已完成"))
                }
            } }.run()
            assertEquals(RunState.COMPLETED, result)
            assertEquals("第二版", CardRepository.get(context, id)?.text)
            assertEquals(1, CardRepository.get(context, id)?.revision)
        }
    }

    @Test fun networkFailureAfterCommitPausesAndResumesWithoutDuplicatingTheNote() = runBlocking {
        isolated { context, source ->
            var step = 0
            assertEquals(RunState.PAUSED, runner(context, source) { _, _, _ ->
                if (step++ == 0) response("apply_changes", changes("capture", create("初稿"))) else throw IOException("offline")
            }.run())
            val note = CardRepository.list(context).single { it.intakeComplete }
            val waiting = checkNotNull(CardRepository.get(context, source.id))
            ConversationCoordinator.appendConversation(context, source.id, waiting.revision,
                "${System.currentTimeMillis()}-${UUID.randomUUID()}", floatArrayOf(0f), "继续整理")
            val resumed = checkNotNull(CardRepository.get(context, source.id))
            step = 0
            assertEquals(RunState.COMPLETED, runner(context, resumed) { _, _, request -> when (step++) {
                0 -> {
                    assertTrue(request.toString().contains("capture"))
                    assertTrue(request.toString().contains("继续整理"))
                    response("read_note", JSONObject().put("id", note.id))
                }
                1 -> response("apply_changes", changes("revise", JSONObject().put("operation", "edit").put("id", note.id)
                    .put("revision", lastOutput(request).getInt("revision")).put("content", "整理后的初稿")))
                else -> response("finish", JSONObject().put("message", "已续办完成"))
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
                    interrupted = HarnessStore.interruptForInput(context, source)
                    response("apply_changes", changes("stale", create("旧模型不应写入")))
                }.run()
            }.exceptionOrNull()
            assertTrue(error is CancellationException)
            assertNotNull(interrupted)
            assertFalse(CardRepository.list(context).any { it.intakeComplete })
            assertTrue(HarnessStore.resumeInterruptedInput(context, source.id, interrupted!!.revision))
            var step = 0
            assertEquals(RunState.COMPLETED, runner(context, checkNotNull(CardRepository.get(context, source.id))) { _, _, _ ->
                if (step++ == 0) response("apply_changes", changes("fresh", create("新任务内容")))
                else response("finish", JSONObject().put("message", "已完成"))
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
                    response("finish", JSONObject().put("message", "完成"))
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
                    response("finish", JSONObject().put("message", "参数无效，未保存"))
                }
            }.run()
            assertEquals(RunState.COMPLETED, result)
            assertTrue(CardRepository.list(context).isEmpty())
        }
    }

    @Test fun bulkChangesExecuteOnlyAfterFreshApprovalAndCancelStopsTheRun() = runBlocking {
        for (approve in listOf(true, false)) isolated { context, source ->
            var step = 0
            var ids = emptyList<String>()
            val revisions = mutableMapOf<String, Int>()
            val result = runner(context, source) { _, _, request -> when (step++) {
                0 -> response("apply_changes", changes("capture", create("原始资料甲"), create("原始资料乙")))
                1 -> {
                    val notes = lastOutput(request).getJSONArray("notes")
                    ids = (0 until notes.length()).map { notes.getJSONObject(it).getString("id") }
                    response("read_note", JSONObject().put("id", ids[0]))
                }
                2 -> {
                    revisions[ids[0]] = lastOutput(request).getInt("revision")
                    response("read_note", JSONObject().put("id", ids[1]))
                }
                3 -> {
                    revisions[ids[1]] = lastOutput(request).getInt("revision")
                    response("apply_changes", changes("archive", *ids.map { JSONObject().put("operation", "archive")
                        .put("id", it).put("revision", revisions.getValue(it)) }.toTypedArray()))
                }
                else -> error("must pause for user authorization")
            } }.run()
            assertEquals(RunState.WAITING_USER, result)
            assertTrue(ids.all { CardRepository.get(context, it)?.archived == false })
            val waiting = checkNotNull(CardRepository.get(context, source.id))
            ConversationCoordinator.appendConversation(context, source.id, waiting.revision,
                "${System.currentTimeMillis()}-${UUID.randomUUID()}", floatArrayOf(0f), if (approve) "确认执行这两项归档" else "取消归档")
            var requests = 0
            val completed = runner(context, checkNotNull(CardRepository.get(context, source.id))) { _, _, request ->
                requests++
                if (request.getString("instructions").startsWith("理解用户对当前待授权")) {
                    JSONObject().put("status", "completed").put("output", JSONArray().put(JSONObject().put("type", "message")
                        .put("content", JSONArray().put(JSONObject().put("type", "output_text").put("text", JSONObject()
                            .put("outcome", if (approve) "approve" else "cancel").put("explanation", "用户明确表达决定").toString()))))).toString()
                } else {
                    assertTrue(approve)
                    assertEquals("committed", lastOutput(request).getString("status"))
                    response("finish", JSONObject().put("message", "归档完成"))
                }
            }.run()
            assertEquals(if (approve) RunState.COMPLETED else RunState.CANCELLED, completed)
            assertTrue(ids.all { CardRepository.get(context, it)?.archived == approve })
            assertEquals(if (approve) 2 else 1, requests)
        }
    }
}
