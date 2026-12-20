package com.locusable.admh.data

import com.locusable.admh.data.memory.createJournal
import com.locusable.admh.data.memory.createJournalWork
import com.locusable.admh.data.memory.createJournalReview
import com.locusable.admh.data.memory.createJournalRecovery
import com.locusable.admh.data.memory.createJournalCategories
import com.locusable.admh.data.memory.migrateJournalCategories
import com.locusable.admh.data.memory.createBlockLinking
import com.locusable.admh.data.memory.MAX_AUTO_LINKS
import com.locusable.admh.data.memory.createJournalAssistant
import com.locusable.admh.data.memory.createTaskCheckpoints
import com.locusable.admh.data.memory.createPageAliases
import com.locusable.admh.data.memory.upgradeDailySummary
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.locusable.admh.data.memory.createMemoryTables
import com.locusable.admh.data.memory.createMemoryVectors
import com.locusable.admh.data.memory.migrateLowInformationTranscripts
import com.locusable.admh.data.memory.restoreLinkedLowInformation
import com.locusable.admh.speaker.createSpeakerTables
import java.io.File
import org.json.JSONObject

internal class RecordingDatabase private constructor(context: Context, path: String) :
    SQLiteOpenHelper(context, path, null, VERSION) {
    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }


    override fun onCreate(db: SQLiteDatabase) {
        db.createMemoryTables()
        db.createSpeakerTables()
        db.createMemoryVectors()
        db.createJournal()
        db.createJournalRecovery()
        db.createBlockLinking()
        db.createJournalWork()
        db.createJournalReview()
        db.createTokenUsageTables()
        db.execSQL("CREATE TABLE conversation_memory(id INTEGER PRIMARY KEY, text TEXT NOT NULL, revision INTEGER NOT NULL)")
        db.createJournalAssistant()
        db.createJournalCategories()
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.upgradeDailySummary(java.time.ZonedDateTime.now())
        if (oldVersion < 3) db.createPageAliases()
        if (oldVersion < 5) db.migrateLowInformationTranscripts()
        if (oldVersion < 6) db.restoreLinkedLowInformation()
        if (oldVersion < 7) db.createTaskCheckpoints()
        if (oldVersion < 8) db.createJournalAssistant()
        if (oldVersion < 9) db.createBlockLinking()
        if (oldVersion == 9) db.execSQL("""INSERT INTO block_link_pending(block_id)
            SELECT source FROM block_reference WHERE automatic=1 GROUP BY source HAVING count(*)>$MAX_AUTO_LINKS
            ON CONFLICT(block_id) DO UPDATE SET historical=0""")
        if (oldVersion < 12) db.removeEventReview()
        if (oldVersion < 11) db.migrateJournalCategories()
        if (oldVersion < 13) db.createJournalRecovery(legacySummaries = oldVersion in 11..12)
        if (oldVersion < 14) db.createJournalWork()
        if (oldVersion < 15) db.createJournalReview()
        // v15 enqueued nearby fillers as standalone evidence. Keep the transcripts for context.
        if (oldVersion == 15) {
            db.execSQL("""DELETE FROM journal_pending WHERE memory_id IN
                (SELECT id FROM ambient_memory WHERE low_info=1)""")
            // Earlier versions did not track edits to children on the review root.
            db.execSQL("""UPDATE journal_review SET auto_revision=-1,needs_review=0 WHERE root_id IN
                (SELECT parent_id FROM block WHERE parent_id IS NOT NULL AND revision>0)""")
        }
    }

    companion object {
        const val VERSION = 16
        private val databases = java.util.concurrent.ConcurrentHashMap<String, RecordingDatabase>()

        fun get(context: Context): RecordingDatabase {
            val path = File(AppStorage.directory(context, "memory"), "journal.db").absolutePath
            return databases.computeIfAbsent(path) {
                RecordingDatabase(context.applicationContext, path).apply { setWriteAheadLoggingEnabled(true) }
            }
        }
    }
}

private fun SQLiteDatabase.removeEventReview() {
    execSQL("DROP TABLE IF EXISTS event_review")
    execSQL("DROP TABLE IF EXISTS journal_text_edit")
    execSQL("""DELETE FROM journal_checkpoint WHERE result GLOB '{"events":*'""")
    val ids = rawQuery("""SELECT id FROM journal_change WHERE instr(previous,'"event_review":')>0
        OR instr(applied,'"event_review":')>0""",null).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) }
    }
    for (column in listOf("previous","applied")) {
        compileStatement("SELECT $column FROM journal_change WHERE id=?").use { read ->
            for (id in ids) {
                read.bindLong(1,id)
                val data = try { JSONObject(read.simpleQueryForString()) } catch (_: org.json.JSONException) { continue }
                if (data.remove("event_review") != null) {
                    execSQL("UPDATE journal_change SET $column=? WHERE id=?",arrayOf<Any>(data.toString(),id))
                }
            }
        }
    }
}

internal inline fun <T> SQLiteDatabase.inTransaction(block: SQLiteDatabase.() -> T): T {
    beginTransaction()
    return try {
        block().also { setTransactionSuccessful() }
    } finally {
        endTransaction()
    }
}
