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
import com.locusable.admh.domain.memory.MemoryDay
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

    @Test fun aDeferredSegmentSurvivesReopeningAndDoesNotHideNewWork() = runBlocking {
        insertPending("a", at)
        insertPending("b", at + 2000)
        JournalStore.deferSegment(context, "a", "context_length_exceeded", at)
        RecordingDatabase.get(context).close()
        fun ids(now: Long) = JournalStore.pending(db, Long.MAX_VALUE, 10, now).map { it.id }
        assertEquals(listOf("b"), ids(at + 90000))
        assertEquals(listOf("a", "b"), ids(at + 900000))
        db.delete("journal_pending", "memory_id=?", arrayOf("a"))
        assertEquals(0L, db.compileStatement("SELECT count(*) FROM journal_retry").simpleQueryForLong())
    }

    @Test fun organizerDefersOnlyTheFailedPrefixAndCommitsTheNextSegment() = runBlocking {
        insertPending("a", at)
        insertPending("b", at + 2000)
        val config = AiConfig(model = "replay-only")
        var requests = 0
        assertFalse(JournalAgent.organize(context, Long.MAX_VALUE, config, {}) { _, _, _ ->
            requests++
            throw RequestContextLimitException()
        })
        assertEquals(2, requests)
        assertEquals(listOf("b"), JournalStore.pending(db, Long.MAX_VALUE, 10).map { it.id })
        assertFalse(JournalAgent.organize(context, Long.MAX_VALUE, config, {}) { _, _, _ ->
            val args = JSONObject().put("events", JSONArray()).put("page_descriptions", JSONArray())
            val call = JSONObject().put("type", "function_call").put("name", "organize_journal")
                .put("call_id", "skip").put("arguments", args.toString())
            JSONObject().put("status", "completed").put("output", JSONArray().put(call)).toString()
        })
        assertTrue(JournalStore.pending(db, Long.MAX_VALUE, 10).isEmpty())
        assertEquals("a", db.compileStatement("SELECT group_concat(memory_id) FROM journal_pending").simpleQueryForString())
        assertEquals(2L, db.compileStatement("SELECT count(*) FROM ambient_memory").simpleQueryForLong())
    }

    @Test fun onlyIrreducibleLimitsAreDeferred() = runBlocking {
        for (error in listOf(RequestContextLimitException(), OutputLimitException(), AgentRequestLimitException(6),
            AiHttpException(400, "too long", "context_length_exceeded"))) {
            val sizes = mutableListOf<Int>()
            var deferred: Exception? = null
            processSummaryPrefix(4, onSingleLimit = { deferred = it }) { sizes.add(it); throw error }
            assertSame(error, deferred)
            assertEquals(listOf(4, 2, 1), sizes)
        }
        val network = IOException("offline")
        val failure = runCatching {
            processSummaryPrefix(1, onSingleLimit = { fail("Network errors must propagate") }) { throw network }
        }
        assertSame(network, failure.exceptionOrNull())
    }

    @Test fun nextDayIsSummarizedWhileAnEarlierDayIsBlockedAndResumedOnlyOnce() = runBlocking {
        repeat(2) { JournalStore.saveBlock(context, null, at + it * 86400000L, EntryDraft("day $it"), null) }
        insertPending("a", at)
        val titles = mutableListOf<String>()
        var cursor = Long.MIN_VALUE
        suspend fun run(from: Long = Long.MIN_VALUE) = JournalAgent.finishDueDays(
            context, {}, day.plusDays(2), from, resumeAt = { cursor = it }
        ) { _, blocks -> blocks.single().title.also(titles::add) }
        assertTrue(run())
        assertEquals(listOf("day 1"), titles)
        assertEquals(MemoryDay(day.toLocalDate(), day.zone).end, cursor)
        db.delete("journal_pending", "memory_id=?", arrayOf("a"))
        assertTrue(run(cursor))
        assertTrue(run())
        assertTrue(run())
        assertEquals(listOf("day 1", "day 0"), titles)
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
