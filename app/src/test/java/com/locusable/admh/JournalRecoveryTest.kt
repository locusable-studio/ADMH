package com.locusable.admh

import android.app.Application
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.util.AtomicFile
import com.locusable.admh.agent.AgentRequestLimitException
import com.locusable.admh.ai.*
import com.locusable.admh.application.memory.*
import com.locusable.admh.capture.AmbientChunk
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.settings.JournalPermissions
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.ui.memory.JournalChatModel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class JournalRecoveryTest {
    private val app = RuntimeEnvironment.getApplication()
    private val root = File(app.filesDir, UUID.randomUUID().toString())
    private val context = object : ContextWrapper(app) {
        override fun getFilesDir() = root
    }
    private val db get() = RecordingDatabase.get(context).writableDatabase
    private val folder get() = AppStorage.directory(context, "recordings/ambient")
    private val day = ZonedDateTime.of(2026, 12, 10, 10, 0, 0, 0, ZoneOffset.UTC)
    private val at = day.toInstant().toEpochMilli()

    @Before fun setup() = AppLanguage.initialize(app)

    @After fun close() {
        RecordingDatabase.get(context).close()
        root.deleteRecursively()
    }

    @Test fun chatCreatesACategoryByPurposeOnlyAfterAnIndependentIntentCheck() = runBlocking {
        val question = "帮我增加个类型，专门收每天跑了多远"
        JournalStore.message(context, true, "unrelated old instruction")
        val initial = JournalCategories.list(db)
        val category = JSONObject().put("name", "跑步里程").put("description", "每次跑步的距离")
        suspend fun submit(sent: Boolean, enabled: Boolean, verdict: String): JournalChatModel {
            JournalPermissions.setAutoApplyDangerous(context, sent)
            val turn = JournalTurn(question, JournalPermissions.autoApplyDangerous(context))
            var step = 0
            val answer = JournalAgent.ask(context, question, AiConfig(model = "replay-only"), turn = turn,
                request = { _, _, body ->
                    val input = body.getJSONArray("input")
                    val last = input.getJSONObject(input.length() - 1)
                    val (name, args) = when (++step) {
                        1 -> "skill" to JSONObject().put("name", "categories")
                        2 -> "list_categories" to JSONObject()
                        3 -> "create_category" to category
                        4 -> "answer_journal" to JSONObject().put("answer", "跑步里程").put("proposal", "")
                            .put("links", JSONArray()).put("confirmation_id", JSONObject(last.getString("output")).getString("confirmation_id"))
                        5 -> {
                            assertTrue(sent)
                            assertEquals(1, body.getJSONArray("tools").length())
                            assertFalse(input.toString().contains("unrelated old instruction"))
                            val data = JSONObject(last.getString("content"))
                            assertEquals(question, data.getString("question"))
                            val change = data.getJSONObject("change")
                            assertEquals("create_category", change.getString("operation"))
                            assertEquals("跑步里程", change.getJSONObject("arguments").getString("name"))
                            "check_journal_write" to JSONObject().put("task_number", 1)
                                .put("operation", "create_category").put("decision", verdict)
                        }
                        else -> error("Unexpected request")
                    }
                    val call = JSONObject().put("type", "function_call").put("name", name)
                        .put("call_id", "step-$step").put("arguments", args.toString())
                    JSONObject().put("status", "completed").put("output", JSONArray().put(call)).toString()
                }, progress = {})
            assertEquals(if (sent) 5 else 4, step)
            assertEquals(initial, JournalCategories.list(db))
            JournalPermissions.setAutoApplyDangerous(context, enabled)
            return JournalChatModel().also {
                it.handleAnswer(context, answer, autoApplyAtSend = turn.autoApplyAtSend)
                assertNull(it.error)
            }
        }
        assertNotNull(submit(false, true, "explicit").confirmation)
        assertNotNull(submit(true, false, "explicit").confirmation)
        assertNotNull(submit(true, true, "unclear").confirmation)
        assertNull(submit(true, true, "explicit").confirmation)
        assertEquals(initial.size + 1, JournalCategories.list(db).size)
        assertEquals("跑步里程", JournalCategories.list(db).last().name)
        assertEquals(1, JournalHistory.list(db, 0).size)
    }

    @Test fun aQuestionCannotSaveAnUnrequestedNoteAndFailedChecksNeverWrite() = runBlocking {
        val question = "他说「帮我记下地址」，当时说的是哪里？"
        val config = AiConfig(model = "replay-only")
        JournalPermissions.setAutoApplyDangerous(context, true)
        suspend fun submit(offline: Boolean): JournalChatModel {
            var step = 0
            val answer = JournalAgent.ask(context, question, config, turn = JournalTurn(question, true),
                request = { _, _, body ->
                    val (name, args) = when (++step) {
                        1 -> "answer_journal" to JSONObject().put("answer", "地址")
                            .put("links", JSONArray()).put("proposal", "地址在书房")
                        2 -> {
                            if (offline) throw IOException()
                            "check_journal_write" to JSONObject().put("operation", "add_note")
                                .put("task_number", 1).put("decision", "not_requested")
                        }
                        3 -> {
                            val input = body.getJSONArray("input")
                            assertTrue(JSONObject(input.getJSONObject(input.length()-1).getString("output")).has("error"))
                            "answer_journal" to JSONObject().put("answer", "找不到地址")
                                .put("links", JSONArray()).put("proposal", "")
                        }
                        else -> error("Unexpected retry")
                    }
                    val call = JSONObject().put("type", "function_call").put("name", name)
                        .put("call_id", "step-$step").put("arguments", args.toString())
                    JSONObject().put("status", "completed").put("output", JSONArray().put(call)).toString()
                }, progress = {})
            assertEquals(if (offline) 2 else 3, step)
            return JournalChatModel().also { it.handleAnswer(context, answer) }
        }
        assertTrue(submit(false).proposal.isEmpty())
        assertEquals("地址在书房", submit(true).proposal)
        assertTrue(JournalStore.blocks(db).isEmpty())
        assertTrue(JournalHistory.list(db, 0).isEmpty())
    }

    @Test fun interruptedFirstWriteAndCorruptTailCannotFreezeTheJournal() = runBlocking {
        val metadata = AtomicFile(File(folder, "1000-${UUID.randomUUID()}.json"))
        metadata.startWrite().use { it.write("partial".toByteArray()) }
        File(folder, "aligned-${UUID.randomUUID()}.state").writeText("{")
        AmbientChunk.finishInterruptedSessions(context)
        AmbientChunk.finishInterruptedSessions(context)
        assertTrue(AmbientChunk.pending(context).isEmpty())
        assertEquals(9000L, AmbientChunk.transcriptionCutoff(context, 9000L))
        assertEquals(setOf("partial", "{"), folder.listFiles()!!.map { it.readText() }.toSet())
    }

    @Test fun activeAndRecoverableAudioStillHoldTheCutoff() = runBlocking {
        assertEquals(9000L, AmbientChunk.transcriptionCutoff(context, 9000L))
        AmbientChunk.create(context, "session", 1000L).use {
            assertTrue(AmbientChunk.pending(context).isEmpty())
            assertEquals(1000L, AmbientChunk.transcriptionCutoff(context, 9000L))
        }
        val id = AmbientChunk.pending(context).single()
        val base = File(folder, "$id.json")
        assertTrue(base.renameTo(File(folder, "$id.json.bak")))
        AmbientChunk.finishInterruptedSessions(context)
        assertTrue(id in AmbientChunk.pending(context))
        assertEquals(1000L, AmbientChunk.transcriptionCutoff(context, 9000L))
    }

    private fun insertPending(id: String, time: Long) {
        db.execSQL("""INSERT INTO ambient_memory(id,session_id,started_at,ended_at,text)
            VALUES(?,'session',?,?,'First day still pending')""", arrayOf<Any>(id, time, time + 1000))
    }

    @Test fun aDeferredHeadSurvivesReopeningAndStaysFirst() = runBlocking {
        insertPending("a", at)
        insertPending("b", at + 2000)
        JournalStore.deferSegment(context, "a", "context_length_exceeded", at)
        RecordingDatabase.get(context).close()
        fun ids(now: Long) = JournalStore.pending(db, Long.MAX_VALUE, 10, now).map { it.id }
        assertTrue(ids(at + 90000).isEmpty())
        assertEquals(listOf("a"), ids(at + 900000))
        db.delete("journal_pending", "memory_id=?", arrayOf("a"))
        assertEquals(listOf("b"), ids(at + 900000))
        assertEquals(0L, db.compileStatement("SELECT count(*) FROM journal_retry").simpleQueryForLong())
    }

    @Test fun organizerResumesAtTheSamePassageBeforeAdvancing() = runBlocking {
        insertPending("a", at)
        insertPending("b", at + 2000)
        val config = AiConfig(model = "replay-only")
        var requests = 0
        assertFalse(JournalAgent.organize(context, Long.MAX_VALUE, config, {}) { _, _, _ ->
            requests++
            throw RequestContextLimitException()
        })
        assertEquals(2, requests)
        assertTrue(JournalStore.pending(db,Long.MAX_VALUE,10).isEmpty())
        assertTrue(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,_ -> error("Cannot overtake") })
        db.execSQL("UPDATE journal_retry SET retry_at=0")
        assertFalse(JournalAgent.organize(context, Long.MAX_VALUE, config, {}) { _, _, body ->
            val args = JSONObject().put("events", JSONArray()).put("page_descriptions", JSONArray())
                .put("skip_reason","重复内容，无新增事实")
                .put("skipped_sources", JSONArray().put(body.getJSONArray("input").let {
                    JSONObject(it.getJSONObject(it.length()-1).getString("content")).getJSONArray("segments").getJSONObject(0).getString("id")
                }))
            val call = JSONObject().put("type", "function_call").put("name", "organize_journal")
                .put("call_id", "skip").put("arguments", args.toString())
            JSONObject().put("status", "completed").put("output", JSONArray().put(call)).toString()
        })
        assertEquals("b",JournalStore.pending(db,Long.MAX_VALUE,10).single().id)
        assertEquals("b", db.compileStatement("SELECT group_concat(memory_id) FROM journal_pending").simpleQueryForString())
        assertEquals(2L, db.compileStatement("SELECT count(*) FROM ambient_memory").simpleQueryForLong())
    }

    @Test fun onlyIrreducibleLimitsAreDeferred() = runBlocking {
        for (error in listOf(RequestContextLimitException(), OutputLimitException(), AgentRequestLimitException(6),
            AiHttpException(400, "too long", "context_length_exceeded"))) {
            val sizes = mutableListOf<Int>()
            var deferred: Exception? = null
            processSummaryPrefix(4, onSingleLimit = { deferred = it }) { sizes.add(it); throw error }
            assertSame(error, deferred)
            assertEquals(if (error is AgentRequestLimitException) listOf(4,1) else listOf(4,2,1), sizes)
        }
        val network = IOException("offline")
        val failure = runCatching {
            processSummaryPrefix(1, onSingleLimit = { fail("Network errors must propagate") }) { throw network }
        }
        assertSame(network, failure.exceptionOrNull())
    }

    @Test fun summariesWaitForEarlierUnfinishedDays() = runBlocking {
        repeat(2) { JournalStore.saveBlock(context,null,at + it * 86400000L,EntryDraft("day $it"),null) }
        insertPending("a",at)
        val titles = mutableListOf<String>()
        suspend fun run() = JournalAgent.finishDueDays(context,{},day.plusDays(2)) { _,blocks ->
            blocks.single().title.also(titles::add)
        }
        assertTrue(run())
        assertTrue(titles.isEmpty())
        db.delete("journal_pending","memory_id=?",arrayOf("a"))
        assertTrue(run())
        assertTrue(run())
        assertEquals(listOf("day 0","day 1"),titles)
    }

    @Test fun audioProcessingStopsAtFirstUnfinishedChunk() = runBlocking {
        for (throws in listOf(false,true)) {
            val seen = mutableListOf<String>()
            assertFalse(com.locusable.admh.capture.drainAmbientChunks(listOf("a","b","c"),process = {
                seen.add(it)
                if (it=="b" && throws) throw IOException("busy")
                it!="b"
            }))
            assertEquals(listOf("a","b"),seen)
        }
    }

    @Test fun titleUniquenessIsIndependentOfSearchPagination() = runBlocking {
        val id = JournalStore.saveBlock(context, null, at, EntryDraft("Work"), null)
        val row = JournalStore.blocks(db, id = id).single()
        assertTrue(JournalStore.hasUniqueTitle(db, row))
        JournalStore.saveBlock(context, null, at - 86400000L, EntryDraft("WORK"), null)
        assertFalse(JournalStore.hasUniqueTitle(db, row))
        val accent = JournalStore.saveBlock(context, null, at, EntryDraft("Résumé"), null)
        JournalStore.saveBlock(context, null, at, EntryDraft("RÉSUMÉ"), null)
        assertFalse(JournalStore.hasUniqueTitle(db, JournalStore.blocks(db, id = accent).single()))
    }

    @Test fun alreadyMigratedSnapshotsStayLocalUntilExplicitlyRefreshed() = runBlocking {
        val date = MemoryDay(day.toLocalDate(), day.zone)
        JournalStore.saveBlock(context, null, at, EntryDraft("Film club"), null)
        db.execSQL("INSERT INTO journal_summary VALUES(?,?,?)", arrayOf<Any>(date.start, date.end, "Old bill"))
        db.execSQL("DELETE FROM journal_dirty")
        db.execSQL("DROP TABLE journal_snapshot")
        db.execSQL("DROP TABLE journal_retry")
        db.version = 12
        RecordingDatabase.get(context).close()
        assertEquals(RecordingDatabase.VERSION, db.version)
        val read = conversationTools(context, ConversationTime(day.plusDays(1)), mutableMapOf()) {}
            .getValue("read_daily_summaries")
        suspend fun summaries() = read.execute(JSONObject().put("date", date.date.toString())).getJSONArray("summaries")
        assertEquals(0, summaries().length())
        assertEquals("Old bill", db.compileStatement("SELECT content FROM journal_summary").simpleQueryForString())
        assertEquals(0L, db.compileStatement("SELECT count(*) FROM journal_dirty").simpleQueryForLong())
        JournalStore.requestSummaryRefresh(context, date)
        assertTrue(JournalAgent.finishDueDays(context, {}, day.plusDays(1)) { _, rows -> rows.single().title })
        assertEquals("Film club", summaries().getJSONObject(0).getString("content"))
        assertEquals(0L, db.compileStatement("SELECT count(*) FROM journal_snapshot").simpleQueryForLong())
    }

    @Test fun categoryMigrationInvalidatesOnlyAffectedSummaries() {
        val file = File(AppStorage.directory(context, "memory"), "journal.db")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            old.createMemoryTables()
            old.execSQL("""CREATE TABLE block(id TEXT PRIMARY KEY NOT NULL,occurred_at INTEGER NOT NULL,
                kind TEXT NOT NULL,title TEXT NOT NULL,body TEXT NOT NULL,parent_id TEXT REFERENCES block(id) ON DELETE SET NULL,
                value TEXT NOT NULL,unit TEXT NOT NULL,done INTEGER NOT NULL DEFAULT 0,revision INTEGER NOT NULL DEFAULT 0)""")
            old.createJournalRelations()
            old.createBlockLinking()
            old.createJournalAssistant()
            old.execSQL("""INSERT INTO block VALUES
                ('bill',1000,'ledger','Breakfast','Cafe',NULL,'12','USD',0,0),
                ('thing',1001,'item','HDMI adapter','',NULL,'Backpack','',0,0),
                ('other',86400000,'note','Film club','',NULL,'','',0,0)""")
            old.execSQL("""INSERT INTO journal_summary VALUES
                (0,86400000,'Spent $12 at Cafe'),(86400000,172800000,'Film club')""")
            old.execSQL("DELETE FROM journal_dirty")
            old.version = 10
        }
        assertEquals(RecordingDatabase.VERSION, db.version)
        assertTrue(JournalStore.blocks(db, id = "bill").isEmpty())
        assertEquals("Backpack", JournalStore.blocks(db, category = "items").single().body)
        assertEquals("Film club", db.compileStatement("SELECT group_concat(content) FROM journal_summary").simpleQueryForString())
        assertEquals(1000L, db.compileStatement("SELECT min(occurred_at) FROM journal_dirty").simpleQueryForLong())
        assertEquals(0, db.rawQuery("PRAGMA foreign_key_check", null).use { it.count })
    }
}
