package com.locusable.admh.data.session

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.RecordingDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal object SessionStore {
    private val mutex = Mutex()

    suspend fun <T> locked(context: Context, block: (SQLiteDatabase) -> T): T = locked(context, "session", block)

    suspend fun <T> locked(context: Context, operation: String, block: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) {
        val queuedAt = android.os.SystemClock.elapsedRealtime()
        mutex.withLock {
            val startedAt = android.os.SystemClock.elapsedRealtime()
            try {
                block(RecordingDatabase.get(context).writableDatabase)
            } finally {
                val waitMs = startedAt - queuedAt
                val holdMs = android.os.SystemClock.elapsedRealtime() - startedAt
                if (waitMs >= 500 || holdMs >= 500) {
                    android.util.Log.w("AdmhDatabase", "$operation wait_ms=$waitMs hold_ms=$holdMs")
                }
            }
        }
    }

    suspend fun <T> read(context: Context, block: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) {
        block(RecordingDatabase.get(context).readableDatabase)
    }

    suspend fun <T> readSnapshot(context: Context, block: (SQLiteDatabase) -> T): T {
        if (android.os.Build.VERSION.SDK_INT < 35) return locked(context, "read-snapshot", block)
        return read(context) { db ->
            db.beginTransactionReadOnly()
            try {
                block(db).also { db.setTransactionSuccessful() }
            } finally {
                db.endTransaction()
            }
        }
    }
}
