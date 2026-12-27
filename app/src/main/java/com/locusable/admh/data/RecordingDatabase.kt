package com.locusable.admh.data

import com.locusable.admh.data.memory.JournalSchema
import com.locusable.admh.data.memory.createJournalEvents
import com.locusable.admh.data.memory.createJournalContextLimit
import com.locusable.admh.data.memory.createJournalWork
import com.locusable.admh.data.memory.createJournalRecovery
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
import com.locusable.admh.data.memory.migrateLowInformationTranscripts
import com.locusable.admh.data.memory.restoreLinkedLowInformation
import java.io.File
import org.json.JSONObject

internal class RecordingDatabase private constructor(context: Context, path: String) :
    SQLiteOpenHelper(context, path, null, VERSION) {
    override fun onConfigure(db: SQLiteDatabase) {
        // Earlier migrations rely on cascading deletes. Finish those with enforcement on
        // before SQLiteOpenHelper starts the table rebuild transaction.
        if (db.version in 1..18) {
            db.setForeignKeyConstraintsEnabled(true)
            db.inTransaction {
                upgradeLegacy(this,version)
                version = 19
            }
        }
        db.setForeignKeyConstraintsEnabled(db.version !in 19..20)
    }

    override fun onOpen(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) = JournalSchema.create(db)

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion >= 19)
        if (oldVersion < 21) JournalSchema.upgrade(db)
        if (oldVersion < 22) JournalSchema.upgradeEntityDates(db)
        if (oldVersion < 23) JournalSchema.createChatEvents(db)
    }

    private fun upgradeLegacy(db: SQLiteDatabase, oldVersion: Int) {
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
        if (oldVersion == 15) {
            val key = db.rawQuery("SELECT * FROM ambient_memory LIMIT 0",null).use {
                if (it.getColumnIndex("record_key") >= 0) "record_key" else "id"
            }
            db.execSQL("""DELETE FROM journal_pending WHERE memory_id IN
                (SELECT $key FROM ambient_memory WHERE low_info=1)""")
        }
        if (oldVersion < 18) db.createJournalEvents()
        if (oldVersion < 19) db.createJournalContextLimit()
        if (oldVersion < 17) {
            db.execSQL("DROP TABLE IF EXISTS journal_review")
            db.execSQL("DROP TRIGGER IF EXISTS clear_journal_pending_backoff")
            db.delete("journal_backoff",null,null)
            db.execSQL("UPDATE journal_retry SET retry_at=0")
        }
    }

    companion object {
        const val VERSION = 23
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
