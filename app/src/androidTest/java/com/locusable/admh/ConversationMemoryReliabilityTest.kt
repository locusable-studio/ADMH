package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiHttpException
import com.locusable.admh.ai.RequestContextLimitException
import com.locusable.admh.application.conversation.ConversationMemoryWorker
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.session.ToolResult
import com.locusable.admh.data.settings.StoragePreferences
import com.locusable.admh.tools.ToolCall
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ConversationMemoryReliabilityTest {
    private suspend fun isolated(block: suspend (Context, SQLiteDatabase) -> Unit) {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(app.cacheDir, "conversation-memory-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getFilesDir() = directory
            override fun getNoBackupFilesDir() = File(directory, "no-backup").apply { mkdirs() }
        }
        try {
            block(context, RecordingDatabase.get(context).writableDatabase)
        } finally {
            RecordingDatabase.get(context).close()
            directory.deleteRecursively()
        }
    }

    private fun session(db: SQLiteDatabase, id: String, closed: Boolean = true) {
        db.execSQL("INSERT INTO harness_session(id, created_at, closed_at) VALUES (?, 1, ?)", arrayOf(id, if (closed) 2 else null))
        db.execSQL("""INSERT INTO harness_run(id, session_id, source_id, source_revision,
            input_count, state, created_at, updated_at) VALUES (?, ?, ?, 0, 0, 'COMPLETED', 1, 2)""",
            arrayOf("run-$id", id, "source-$id"))
    }

    private fun event(db: SQLiteDatabase, session: String, content: String, role: String = "user"): Long {
        db.execSQL("INSERT INTO harness_event(session_id, run_id, payload) VALUES (?, ?, ?)", arrayOf(session,
            "run-$session", JSONObject().put("role", role).put("content", content).toString()))
        return ConversationMemory.latestPosition(db)
    }

    @Test fun version24UpgradePreservesJournalAndMigratesLegacyMemory() = runBlocking {
        isolated { context, db ->
            session(db, "before-upgrade")
            val position = event(db, "before-upgrade", "升级前的原始对话")
            StoragePreferences.get(context, "chat-long-term-memory").edit()
                .putString("text", "升级前的偏好").putLong("revision", 7).commit()
            // v24 has the existing schema but no conversation_memory table.
            db.execSQL("DROP TABLE conversation_memory")
            db.execSQL("ALTER TABLE ambient_memory DROP COLUMN speaker_self_coverage")
            db.version = 24
            RecordingDatabase.get(context).close()

            assertEquals(ConversationMemory.Snapshot("升级前的偏好", 0, 7), ConversationMemory.read(context))
            val upgraded = RecordingDatabase.get(context).writableDatabase
            assertEquals(RecordingDatabase.VERSION, upgraded.version)
            upgraded.rawQuery("SELECT json_extract(payload, '$.content') FROM harness_event WHERE position = ?",
                arrayOf(position.toString())).use {
                assertTrue(it.moveToFirst())
                assertEquals("升级前的原始对话", it.getString(0))
            }
        }
    }

    @Test fun legacyJsonMigratesOnceWithoutChangingTheOriginalFile() = runBlocking {
        isolated { context, db ->
            val preferences = StoragePreferences.get(context, "chat-long-term-memory")
            preferences.edit().putString("text", "用户喜欢简洁回答").putLong("through", 17).putLong("revision", 9)
                .putLong("rejectedBatch", 23).putInt("rejectionCount", 2).commit()
            val json = File(AppStorage.directory(context, "settings"), "chat-long-term-memory.json")
            val original = json.readText()
            assertEquals(ConversationMemory.Snapshot("用户喜欢简洁回答", 17, 9), ConversationMemory.read(context))
            assertEquals(ConversationMemory.Rejection(23, 0, 2, null), ConversationMemory.rejection(context))
            assertEquals(original, json.readText())
            assertTrue(ConversationMemory.replace(context, 9, "新摘要"))
            assertEquals(ConversationMemory.Snapshot("新摘要", 17, 10), ConversationMemory.read(context))
            assertEquals(original, json.readText())
            // Subsequent reads cannot overwrite SQL from stale preferences, including after reopen.
            RecordingDatabase.get(context).close()
            assertEquals("新摘要", ConversationMemory.read(context).text)
            assertNull(ConversationMemory.rejection(context))
            assertEquals(original, json.readText())
        }
    }

    @Test fun migrationMarkerRollsBackWithItsEnclosingTransaction() = runBlocking {
        isolated { context, db ->
            StoragePreferences.get(context, "chat-long-term-memory").edit()
                .putString("text", "待迁移").putLong("revision", 6).commit()
            assertTrue(runCatching {
                db.inTransaction {
                    assertEquals("待迁移", ConversationMemory.read(context).text)
                    assertTrue(ConversationMemory.replace(context, 6, "不能提交", 99))
                    throw IOException("abort migration and update")
                }
            }.isFailure)
            db.rawQuery("SELECT COUNT(*) FROM conversation_memory", null).use {
                it.moveToFirst()
                assertEquals(0, it.getInt(0))
            }
            assertEquals(ConversationMemory.Snapshot("待迁移", 0, 6), ConversationMemory.read(context))
        }
    }

    @Test fun memoryRevisionCursorAndToolReceiptCommitAndRollBackTogether() = runBlocking {
        isolated { context, db ->
            val sourceId = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "记住我的偏好", harness = true))
            val run = SessionStore.attach(context, checkNotNull(CardRepository.get(context, sourceId)))
            val call = ToolCall("remember", "update_memory", JSONObject())
            SessionStore.accept(context, run, JSONObject().put("calls", JSONArray().put(call.toJson()))
                .put("items", JSONArray().put(JSONObject().put("type", "function_call")
                    .put("call_id", call.id).put("name", call.name).put("arguments", "{}"))))
            val before = ConversationMemory.read(context)
            // execute first writes memory and harness_call.result, then this trigger aborts the
            // journal append. Both earlier writes must be rolled back by the SAME transaction.
            db.execSQL("""CREATE TEMP TRIGGER fail_memory_receipt BEFORE INSERT ON harness_event
                WHEN json_extract(NEW.payload, '$.role') = 'tool'
                BEGIN SELECT RAISE(ABORT, 'injected receipt failure'); END""")
            assertTrue(runCatching {
                SessionStore.execute(context, run, call) { _, _ ->
                    assertTrue(ConversationMemory.replace(context, before.revision, "喜欢简洁回答", 17, 4))
                    ToolResult(JSONObject().put("status", "committed"))
                }
            }.isFailure)
            assertEquals(before, ConversationMemory.read(context))
            db.rawQuery("SELECT result FROM harness_call WHERE run_id = ? AND call_id = ?", arrayOf(run.id, call.id)).use {
                assertTrue(it.moveToFirst())
                assertTrue(it.isNull(0))
            }
            db.execSQL("DROP TRIGGER fail_memory_receipt")
            SessionStore.execute(context, run, call) { _, _ ->
                assertTrue(ConversationMemory.replace(context, before.revision, "喜欢简洁回答", 17, 4))
                ToolResult(JSONObject().put("status", "committed"))
            }
            val committed = ConversationMemory.read(context)
            assertEquals(ConversationMemory.Snapshot("喜欢简洁回答", 17, before.revision + 1, 4), committed)
            SessionStore.execute(context, run, call) { _, _ -> error("receipt replay must not replace memory again") }
            assertEquals(committed, ConversationMemory.read(context))
            assertFalse(ConversationMemory.replace(context, before.revision, "过期的写入"))
        }
    }

    @Test fun pagesCoverEveryInterleavedSessionEventInAscendingOrder() = runBlocking {
        isolated { context, db ->
            session(db, "a")
            session(db, "b")
            val expected = (0 until 95).map { "message-$it:" + "字".repeat(750) }
            expected.forEachIndexed { index, text -> event(db, if (index % 2 == 0) "a" else "b", text) }
            val through = ConversationMemory.latestPosition(db)
            val actual = mutableListOf<String>()
            var pages = 0
            while (ConversationMemory.read(context).through < through) {
                val base = ConversationMemory.read(context)
                val page = checkNotNull(ConversationMemory.batch(context, base.through, through, base.offset))
                assertTrue(page.transcript.length <= 24_000)
                actual.addAll(page.transcript.split("\n\n").filter(String::isNotEmpty).map { it.removePrefix("USER: ") })
                assertTrue(ConversationMemory.replace(context, base.revision, null, page.through, page.offset))
                assertTrue(++pages < 10)
            }
            // A message may be split at the character budget. Reassemble fragments in order,
            // without relying on page boundaries or silently dropping any suffix.
            assertEquals(expected.joinToString(""), actual.joinToString(""))
            assertTrue(pages >= 3)
            assertNull(ConversationMemory.batch(context, through, through))
        }
    }

    @Test fun fortyEventLimitDoesNotClaimUnreadTail() = runBlocking {
        isolated { context, db ->
            session(db, "a")
            repeat(81) { event(db, "a", "message-$it") }
            val through = ConversationMemory.latestPosition(db)
            val first = checkNotNull(ConversationMemory.batch(context, 0, through))
            assertEquals(40, first.transcript.split("\n\n").size)
            assertEquals(40L, first.through)
            val second = checkNotNull(ConversationMemory.batch(context, first.through, through))
            assertEquals(80L, second.through)
            val third = checkNotNull(ConversationMemory.batch(context, second.through, through))
            assertEquals("USER: message-80", third.transcript)
            assertEquals(through, third.through)
        }
    }

    @Test fun longUnicodeMessageIsFullyCoveredAcrossDurableOffsetCheckpoints() = runBlocking {
        isolated { context, db ->
            session(db, "a")
            val original = "开头" + "😀字".repeat(30_000) + "结尾"
            val through = event(db, "a", original)
            val actual = StringBuilder()
            var pages = 0
            while (ConversationMemory.read(context).through < through) {
                val base = ConversationMemory.read(context)
                val page = checkNotNull(ConversationMemory.batch(context, base.through, through, base.offset))
                assertTrue(page.transcript.length <= 24_000)
                actual.append(page.transcript.removePrefix("USER: "))
                if (page.through == 0L) assertTrue(page.offset > base.offset)
                else assertEquals(0, page.offset)
                assertTrue(ConversationMemory.replace(context, base.revision, null, page.through, page.offset))
                // Reopen between requests to verify the checkpoint is SQL, not process memory.
                RecordingDatabase.get(context).close()
                assertTrue(++pages < 10)
            }
            assertTrue(pages > 1)
            assertEquals(original, actual.toString())
            assertEquals(0, ConversationMemory.read(context).offset)
        }
    }

    @Test fun messageLargerThanCursorWindowCanStillBeReadInBoundedSlices() = runBlocking {
        isolated { context, db ->
            session(db, "a")
            val original = "字".repeat(900_000) + "TAIL" // UTF-8 payload exceeds a typical 2 MiB CursorWindow.
            val through = event(db, "a", original)
            val first = checkNotNull(ConversationMemory.batch(context, 0, through))
            assertEquals(0L, first.through)
            assertTrue(first.offset > 0)
            assertTrue(first.transcript.length <= 24_000)
            assertEquals(original.take(first.offset), first.transcript.removePrefix("USER: "))
            val tail = checkNotNull(ConversationMemory.batch(context, 0, through, 900_000))
            assertEquals("USER: TAIL", tail.transcript)
            assertEquals(through, tail.through)
            assertEquals(0, tail.offset)
        }
    }

    @Test fun openInterleavedSessionIsABarrierNotASkippedHole() = runBlocking {
        isolated { context, db ->
            session(db, "closed")
            session(db, "open", closed = false)
            val firstPosition = event(db, "closed", "first")
            event(db, "open", "must wait")
            val through = event(db, "closed", "last")
            val first = checkNotNull(ConversationMemory.batch(context, 0, through))
            assertEquals(firstPosition, first.through)
            assertEquals("USER: first", first.transcript)
            assertNull(ConversationMemory.batch(context, first.through, through))
            db.execSQL("UPDATE harness_session SET closed_at = 3 WHERE id = 'open'")
            val rest = checkNotNull(ConversationMemory.batch(context, first.through, through))
            assertEquals("USER: must wait\n\nUSER: last", rest.transcript)
            assertEquals(through, rest.through)
        }
    }

    @Test fun threeStructuralFailuresPersistPendingStateWithoutAdvancingOrRetryStorms() = runBlocking {
        isolated { context, db ->
            session(db, "a")
            val through = event(db, "a", "请记住这条用户事实")
            val config = AiConfig("https://example.test/v1", "test", "scripted")
            val before = ConversationMemory.read(context)
            var requests = 0
            repeat(3) { index ->
                val outcome = runCatching {
                    ConversationMemoryWorker.extract(context, through, config, request = { _, _, _ ->
                        requests++
                        throw IllegalArgumentException("invalid model result")
                    })
                }
                assertEquals(index < 2, outcome.isFailure)
                assertEquals(before, ConversationMemory.read(context))
                assertEquals(index + 1, ConversationMemory.rejection(context)?.attempts)
            }
            assertEquals(3, requests)
            assertTrue(ConversationMemory.blocked(context))
            repeat(5) {
                ConversationMemoryWorker.extract(context, through, config, request = { _, _, _ ->
                    requests++
                    error("blocked input must not be requested")
                })
            }
            assertEquals(3, requests)
            val failure = checkNotNull(ConversationMemory.rejection(context))
            assertEquals(through, failure.through)
            assertEquals("IllegalArgumentException", failure.error)
            RecordingDatabase.get(context).close()
            assertEquals(failure, ConversationMemory.rejection(context))
            ConversationMemory.resetRejections(context)
            assertFalse(ConversationMemory.blocked(context))
            assertEquals(before, ConversationMemory.read(context))
            assertTrue(runCatching {
                ConversationMemoryWorker.extract(context, through, config, request = { _, _, _ ->
                    requests++
                    throw IllegalArgumentException("invalid model result")
                })
            }.isFailure)
            assertEquals(4, requests)
            assertEquals(1, ConversationMemory.rejection(context)?.attempts)
            assertTrue(ConversationMemory.replace(context, before.revision, "用户手动修改摘要"))
            assertNull(ConversationMemory.rejection(context))
            assertEquals(0L, ConversationMemory.read(context).through)
        }
    }

    @Test fun rejectedInputDoesNotBlockNewConversation() = runBlocking {
        isolated { context, db ->
            session(db, "a")
            val failed = event(db, "a", "old rejected input")
            val base = ConversationMemory.read(context)
            repeat(3) { ConversationMemory.recordRejection(context, base.revision, failed) }
            val latest = event(db, "a", "new input")
            var requests = 0
            val config = AiConfig("https://example.test/v1", "test", "scripted")
            val failure = runCatching { ConversationMemoryWorker.extract(context, latest, config) { _, _, request ->
                requests++
                val input = request.getJSONArray("input").getJSONObject(0).getString("content")
                assertTrue(input.contains("new input"))
                assertFalse(input.contains("old rejected input"))
                throw IOException("test transport failure")
            } }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertEquals(1, requests)
        }
    }

    @Test fun transportProviderAndLocalBudgetFailuresDoNotPoisonCheckpointAndCanRecover() = runBlocking {
        val failures = listOf(
            IOException("temporary network failure"),
            AiHttpException(429, "rate limited"),
            AiHttpException(503, "temporarily unavailable"),
            RequestContextLimitException(),
        )
        for (failure in failures) isolated { context, db ->
            session(db, "a")
            val through = event(db, "a", "用户事实")
            val config = AiConfig("https://example.test/v1", "test", "scripted")
            val before = ConversationMemory.read(context)
            var requests = 0
            repeat(3) {
                val outcome = runCatching {
                    ConversationMemoryWorker.extract(context, through, config, request = { _, _, _ ->
                        requests++
                        throw failure
                    })
                }
                assertSame(failure, outcome.exceptionOrNull())
                assertEquals(before, ConversationMemory.read(context))
                assertNull(ConversationMemory.rejection(context))
                assertFalse(ConversationMemory.blocked(context))
            }
            assertEquals(3, requests)
            // A later work item can retry the same checkpoint without resetRejections or an edit.
            ConversationMemoryWorker.extract(context, through, config, request = { _, _, _ ->
                requests++
                JSONObject().put("status", "completed").put("output", JSONArray().put(JSONObject()
                    .put("type", "function_call").put("name", "extract_conversation_memory")
                    .put("call_id", "recovered").put("arguments", JSONObject().put("entries", JSONArray()).toString())))
                    .toString()
            })
            assertEquals(4, requests)
            assertEquals(through, ConversationMemory.read(context).through)
            assertEquals(before.text, ConversationMemory.read(context).text)
            assertNull(ConversationMemory.rejection(context))
        }
    }

    @Test fun largerBatchEndpointCannotResetFailureBudgetAtTheSameCheckpoint() = runBlocking {
        isolated { context, _ ->
            val base = ConversationMemory.read(context)
            assertEquals(1, ConversationMemory.recordRejection(context, base.revision, 10))
            assertEquals(2, ConversationMemory.recordRejection(context, base.revision, 20))
            assertEquals(3, ConversationMemory.recordRejection(context, base.revision, 30, 100))
            assertTrue(ConversationMemory.blocked(context))
            assertEquals(base, ConversationMemory.read(context))
            assertNull(ConversationMemory.recordRejection(context, base.revision + 1, 40))
        }
    }

    @Test fun cancellationDoesNotCountAsAnExtractionFailure() = runBlocking {
        isolated { context, db ->
            session(db, "a")
            val through = event(db, "a", "用户事实")
            val result = runCatching {
                ConversationMemoryWorker.extract(context, through, AiConfig("https://example.test/v1", "test", "scripted"),
                    request = { _, _, _ -> throw CancellationException("cancelled") })
            }
            assertTrue(result.exceptionOrNull() is CancellationException)
            assertEquals(0L, ConversationMemory.read(context).through)
            assertNull(ConversationMemory.rejection(context))
        }
    }
}
