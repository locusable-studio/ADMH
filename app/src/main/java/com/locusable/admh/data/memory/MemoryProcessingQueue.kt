package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.session.SessionStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal fun SQLiteDatabase.createMemoryProcessingQueue() {
    execSQL("CREATE TABLE memory_processing_queue (id INTEGER PRIMARY KEY AUTOINCREMENT, slot INTEGER NOT NULL UNIQUE, cutoff INTEGER NOT NULL, last_error TEXT NOT NULL DEFAULT '', stage TEXT NOT NULL DEFAULT 'partition' CHECK(stage IN ('partition','titles','cards','daily','done')))")
    execSQL("CREATE INDEX memory_processing_pending ON memory_processing_queue(id) WHERE stage!='done'")
    execSQL("CREATE INDEX memory_topic_titles_pending ON memory_topic(started_at,id) WHERE closed=1 AND title=''")
    execSQL("CREATE TABLE memory_topic_draft (topic_id TEXT PRIMARY KEY NOT NULL REFERENCES memory_topic(id) ON DELETE CASCADE, cursor_at INTEGER NOT NULL, cursor_id TEXT NOT NULL, title TEXT NOT NULL, summary TEXT NOT NULL)")
}

internal data class MemoryProcessingJob(val id: Long, val cutoff: Long, val stage: String)
internal const val MEMORY_PROCESSING_INTERVAL_MINUTES = 15L

internal object MemoryProcessingQueue {
    private const val INTERVAL = MEMORY_PROCESSING_INTERVAL_MINUTES * 60_000L
    suspend fun enqueue(context: Context, now: Long) = SessionStore.locked(context) { db ->
        db.execSQL("INSERT OR IGNORE INTO memory_processing_queue(slot,cutoff) VALUES (?,?)",arrayOf(now/INTERVAL,now))
    }
    suspend fun head(context: Context, partition: Boolean): MemoryProcessingJob? = SessionStore.locked(context) { db ->
        db.rawQuery(
            "SELECT id,cutoff,stage FROM memory_processing_queue WHERE stage!='done' ORDER BY id LIMIT 1",
            null,
        ).use {
            if (it.moveToFirst()) MemoryProcessingJob(it.getLong(0),it.getLong(1),it.getString(2)).takeIf { job -> (job.stage == "partition") == partition } else null
        }
    }
    val errorsChanged = MutableStateFlow(0L)

    suspend fun report(context: Context, job: MemoryProcessingJob, error: String) {
        val message = error.take(500)
        val changed = SessionStore.locked(context) { db ->
            db.compileStatement("UPDATE memory_processing_queue SET last_error=? WHERE id=? AND stage=? AND last_error<>?")
                .use { statement ->
                    statement.bindString(1, message)
                    statement.bindLong(2, job.id)
                    statement.bindString(3, job.stage)
                    statement.bindString(4, message)
                    statement.executeUpdateDelete() != 0
                }
        }
        if (changed) errorsChanged.update { it + 1 }
    }

    suspend fun blockedHead(context: Context): Pair<Long, String>? = SessionStore.read(context) { db ->
        db.rawQuery("SELECT id,last_error FROM memory_processing_queue WHERE stage!='done' ORDER BY id LIMIT 1", null).use {
            if (it.moveToFirst() && it.getString(1).isNotBlank()) it.getLong(0) to it.getString(1) else null
        }
    }

    suspend fun advance(context: Context, job: MemoryProcessingJob) = SessionStore.locked(context) { db ->
        val stage = when (job.stage) { "partition" -> "titles"; "titles" -> "cards"; "cards" -> "daily"; "daily" -> "done"; else -> error("Invalid queue stage") }
        db.execSQL("UPDATE memory_processing_queue SET stage=? WHERE id=? AND stage=?",arrayOf(stage,job.id,job.stage))
    }
}
