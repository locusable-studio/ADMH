package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.session.SessionStore

internal fun SQLiteDatabase.createJournalWork() {
    execSQL("""CREATE TABLE IF NOT EXISTS journal_backoff(
        job TEXT PRIMARY KEY NOT NULL, failures INTEGER NOT NULL, retry_at INTEGER NOT NULL)""")
    execSQL("""CREATE TABLE IF NOT EXISTS journal_batch_size(
        memory_id TEXT PRIMARY KEY NOT NULL REFERENCES journal_pending(memory_id) ON DELETE CASCADE,
        size INTEGER NOT NULL)""")
    execSQL("""CREATE TABLE IF NOT EXISTS journal_skipped(
        memory_id TEXT PRIMARY KEY NOT NULL REFERENCES ambient_memory(id) ON DELETE CASCADE)""")
    execSQL("""CREATE TRIGGER IF NOT EXISTS clear_block_link_pending_backoff AFTER DELETE ON block_link_pending BEGIN
        DELETE FROM journal_backoff WHERE job='link/' || OLD.block_id;
    END""")
}

internal object JournalWork {
    const val PROVIDER = "provider"
    const val RETRY_MILLIS = 30_000L

    fun ready(db: SQLiteDatabase, job: String, now: Long = System.currentTimeMillis()): Boolean =
        db.rawQuery("SELECT retry_at FROM journal_backoff WHERE job=?",arrayOf(job)).use {
            !it.moveToFirst() || it.getLong(0) <= now
        }

    fun success(db: SQLiteDatabase, job: String) {
        db.delete("journal_backoff","job=?",arrayOf(job))
    }

    fun defer(db: SQLiteDatabase, job: String, now: Long, delay: Long = RETRY_MILLIS) {
        db.execSQL("""INSERT INTO journal_backoff(job,failures,retry_at) VALUES(?,1,?)
            ON CONFLICT(job) DO UPDATE SET failures=failures+1,retry_at=max(retry_at,excluded.retry_at)""",
            arrayOf<Any>(job,now+delay))
    }

    fun nextRetry(db: SQLiteDatabase, now: Long): Long? =
        db.rawQuery("""SELECT min(retry_at) FROM (
            SELECT retry_at FROM journal_retry WHERE retry_at>?
            UNION ALL SELECT retry_at FROM journal_backoff WHERE retry_at>?)""",
            arrayOf(now.toString(),now.toString())).use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
        }

    fun batchSize(db: SQLiteDatabase, first: String, default: Int): Int =
        db.rawQuery("SELECT size FROM journal_batch_size WHERE memory_id=?",arrayOf(first)).use {
            if (it.moveToFirst()) minOf(default,it.getInt(0)) else default
        }

    suspend fun rememberSize(context: Context, ids: List<String>, size: Int) =
        SessionStore.locked(context) { db -> db.inTransaction {
            for (id in ids) execSQL("""INSERT INTO journal_batch_size
                SELECT memory_id,? FROM journal_pending WHERE memory_id=?
                ON CONFLICT(memory_id) DO UPDATE SET size=min(size,excluded.size)""", arrayOf<Any>(size,id))
        } }

    suspend fun configurationChanged(context: Context) {
        SessionStore.locked(context) { db -> db.inTransaction {
            delete("journal_backoff",null,null)
            delete("journal_retry",null,null)
            delete("journal_batch_size",null,null)
        } }
    }
}
