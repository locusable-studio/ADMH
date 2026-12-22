package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemorySegment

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

internal fun SQLiteDatabase.createJournalContextLimit() {
    execSQL("""CREATE TABLE IF NOT EXISTS journal_context_limit(
        memory_id TEXT PRIMARY KEY NOT NULL REFERENCES journal_pending(memory_id) ON DELETE CASCADE,
        level INTEGER NOT NULL)""")
}

internal object JournalWork {
    const val BATCH_LIMIT = 256
    const val TEXT_LIMIT = 12000
    const val QUIET_MILLIS = 45_000L

    fun fullHead(db: SQLiteDatabase): String? =
        db.rawQuery("""SELECT p.memory_id,length(m.text) FROM journal_pending p
            JOIN ambient_memory m ON p.memory_id=m.record_key WHERE m.low_info=0
            ORDER BY p.started_at,p.memory_id LIMIT $BATCH_LIMIT""",null).use { rows ->
            if (!rows.moveToFirst()) return@use null
            val head = rows.getString(0)
            if (rows.count == BATCH_LIMIT) return@use head
            var length = 0L
            do {
                length += rows.getLong(1)
                if (length >= TEXT_LIMIT) return@use head
            } while (rows.moveToNext())
            null
        }

    fun full(db: SQLiteDatabase) = fullHead(db) != null

    fun waitForAudio(db: SQLiteDatabase, cutoff: Long) {
        db.execSQL("""INSERT OR IGNORE INTO journal_audio_wait(memory_id) SELECT memory_id FROM (
            SELECT p.memory_id,m.ended_at FROM journal_pending p JOIN ambient_memory m ON m.record_key=p.memory_id
            ORDER BY p.started_at,p.memory_id LIMIT 1) WHERE ended_at>?""",arrayOf(cutoff))
    }

    fun waitingForAudio(db: SQLiteDatabase): Boolean =
        db.rawQuery("""SELECT 1 FROM journal_audio_wait WHERE memory_id=(
            SELECT memory_id FROM journal_pending ORDER BY started_at,memory_id LIMIT 1)""",null).use { it.moveToFirst() }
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

    // The last audio chunk can finish without yielding any more transcript changes.
    // New speech keeps its quiet period unless it has already filled the next batch.
    fun readyPrefix(db: SQLiteDatabase, rows: List<MemorySegment>, now: Long): Int {
        val first = rows.firstOrNull() ?: return 0
        if (!first.eligibleForAi || rows.last().endedAt <= now - QUIET_MILLIS || full(db)) return rows.size
        val retry = db.rawQuery("SELECT 1 FROM journal_retry WHERE memory_id=?",arrayOf(first.id)).use { it.moveToFirst() }
        if (retry) return 1
        // A new utterance must not hold an already quiet, older conversation hostage.
        val boundary = (1 until rows.size).lastOrNull { rows[it].startedAt - rows[it - 1].endedAt >= QUIET_MILLIS }
        return boundary ?: 0
    }

    fun headWakeDelay(db: SQLiteDatabase, startedAt: Long, cutoff: Long, now: Long): Long? =
        db.rawQuery("""SELECT m.ended_at,r.retry_at FROM journal_pending p
            JOIN ambient_memory m ON m.record_key=p.memory_id
            LEFT JOIN journal_retry r ON r.memory_id=p.memory_id
            ORDER BY p.started_at,p.memory_id LIMIT 1""",null).use {
            when {
                !it.moveToFirst() -> null
                it.getLong(1) > now -> it.getLong(1) - now
                it.getLong(0) > startedAt -> if (full(db)) 0L else null
                it.getLong(0) > cutoff -> RETRY_MILLIS
                !it.isNull(1) || full(db) -> 0L
                else -> {
                    val rows = JournalStore.pending(db,cutoff,BATCH_LIMIT,now)
                    if (rows.isEmpty() || readyPrefix(db,rows,now) > 0) 0L
                    else (rows.last().endedAt + QUIET_MILLIS - now).coerceAtLeast(0)
                }
            }
        }

    fun contextLevel(db: SQLiteDatabase, id: String): Int =
        db.rawQuery("SELECT level FROM journal_context_limit WHERE memory_id=?",arrayOf(id)).use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }

    suspend fun rememberContextLevel(context: Context, id: String, level: Int) =
        SessionStore.locked(context) { db ->
            db.execSQL("""INSERT INTO journal_context_limit(memory_id,level)
                SELECT memory_id,? FROM journal_pending WHERE memory_id=?
                ON CONFLICT(memory_id) DO UPDATE SET level=excluded.level""", arrayOf<Any>(level,id))
        }

    fun batchSize(db: SQLiteDatabase, first: String, default: Int): Int =
        db.rawQuery("SELECT size FROM journal_batch_size WHERE memory_id=?",arrayOf(first)).use {
            if (it.moveToFirst()) minOf(default,it.getInt(0)) else default
        }

    suspend fun rememberSize(context: Context, ids: List<String>, size: Int) =
        SessionStore.locked(context) { db -> db.inTransaction {
            for (id in ids) db.delete("journal_context_limit","memory_id=?",arrayOf(id))
            for (id in ids) execSQL("""INSERT INTO journal_batch_size(memory_id,size)
                SELECT memory_id,? FROM journal_pending WHERE memory_id=?
                ON CONFLICT(memory_id) DO UPDATE SET size=min(size,excluded.size)""", arrayOf<Any>(size,id))
        } }

    suspend fun configurationChanged(context: Context) {
        SessionStore.locked(context) { db -> db.inTransaction {
            delete("journal_backoff",null,null)
            delete("journal_retry",null,null)
            delete("journal_batch_size",null,null)
            delete("journal_context_limit",null,null)
        } }
    }
}
