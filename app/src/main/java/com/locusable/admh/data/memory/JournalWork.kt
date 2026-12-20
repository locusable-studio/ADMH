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
    for ((table, id, prefix) in listOf(Triple("journal_pending","memory_id","source/"),
        Triple("block_link_pending","block_id","link/"))) {
        execSQL("""CREATE TRIGGER IF NOT EXISTS clear_${table}_backoff AFTER DELETE ON $table BEGIN
            DELETE FROM journal_backoff WHERE job='$prefix' || OLD.$id;
        END""")
    }
}

/** Keep failures across Worker replacements. Only committed progress resets a queue's streak. */
internal object JournalWork {
    const val ORGANIZE = "organize"
    const val REVIEW = "review"
    const val LINKS = "links"
    const val SUMMARY = "summary"
    const val PROVIDER = "provider"

    fun ready(db: SQLiteDatabase, job: String, now: Long = System.currentTimeMillis()): Boolean =
        db.rawQuery("SELECT retry_at FROM journal_backoff WHERE job=?",arrayOf(job)).use {
            !it.moveToFirst() || it.getLong(0) <= now
        }

    fun success(db: SQLiteDatabase, job: String) {
        db.delete("journal_backoff","job=?",arrayOf(job))
        if (job == ORGANIZE || job == REVIEW || job == SUMMARY || job == LINKS) {
            db.delete("journal_backoff","job=? AND retry_at<=?",arrayOf(PROVIDER,System.currentTimeMillis().toString()))
        }
    }

    // The first isolated failure may be specific to a source. A second consecutive failure
    // also cools down the whole queue so a broken provider cannot exhaust every source.
    fun fail(db: SQLiteDatabase, job: String, now: Long, queue: Boolean = false,
        minimumDelay: Long = 0): Long {
        val previous = db.rawQuery("SELECT failures,retry_at FROM journal_backoff WHERE job=?",arrayOf(job)).use {
            if (!it.moveToFirst()) 0 else {
                if (job == PROVIDER && it.getLong(1) > now) {
                    val until = maxOf(it.getLong(1),now+minimumDelay)
                    db.execSQL("UPDATE journal_backoff SET retry_at=? WHERE job=?",arrayOf<Any>(until,job))
                    return until
                }
                it.getInt(0)
            }
        }
        val attempt = previous + 1
        // Long delays belong to the individual failure, never to unrelated queue items.
        val delay = when (if (queue) minOf(1,previous) else attempt) {
            0 -> 0L
            1 -> 15 * 60_000L
            2 -> 60 * 60_000L
            3 -> 6 * 60 * 60_000L
            else -> 24 * 60 * 60_000L
        }
        val until = now + maxOf(minimumDelay,delay)
        db.execSQL("INSERT OR REPLACE INTO journal_backoff VALUES(?,?,?)", arrayOf<Any>(job,attempt,until))
        return until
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
