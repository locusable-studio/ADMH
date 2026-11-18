package com.locusable.admh.data.session

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.AtomicFile
import com.locusable.admh.agent.AgentTranscript
import com.locusable.admh.data.inTransaction
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal fun SQLiteDatabase.createTaskSessions() {
    execSQL("CREATE TABLE agent_task_session (id TEXT PRIMARY KEY NOT NULL, history TEXT NOT NULL DEFAULT '[]', receipt TEXT, updated_at INTEGER NOT NULL)")
}

internal class ProcessingCheckpoint(private val context: Context, key: String) {
    private val id = UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8)).toString()
    private val legacy = AtomicFile(File(com.locusable.admh.data.AppStorage.directory(context, "tasks/processing"), "$id.json"))

    suspend fun read(): JSONArray? = SessionStore.locked(context) { db ->
        db.rawQuery("SELECT history,receipt FROM agent_task_session WHERE id=?", arrayOf(id)).use { cursor ->
            if (cursor.moveToFirst()) {
                val history = JSONArray(cursor.getString(0))
                if (!cursor.isNull(1)) {
                    val receipt = JSONObject(cursor.getString(1))
                    val pending = (history.length() - 1 downTo 0).map { history.getJSONObject(it) }
                        .firstOrNull { it.has("pending_command") && JSONObject(it.getString("pending_command")).optString("tool") == "save_result" }
                    if (pending != null) {
                        val callId = pending.getString("pending_id")
                        val recorded = (0 until history.length()).any { history.getJSONObject(it).optString("callId") == callId && history.getJSONObject(it).optString("role") == "tool" }
                        if (!recorded) history.put(AgentTranscript.toolResult(callId, "save_result", receipt))
                    }
                }
                history
            } else {
                val old = try { JSONArray(legacy.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }) }
                    catch (_: java.io.FileNotFoundException) { null }
                if (old != null) writeLocked(db, old)
                old
            }
        }
    }

    private fun writeLocked(db: SQLiteDatabase, history: JSONArray) {
        db.execSQL("INSERT INTO agent_task_session(id,history,updated_at) VALUES(?,?,?) ON CONFLICT(id) DO UPDATE SET history=excluded.history,updated_at=excluded.updated_at",
            arrayOf(id, history.toString(), System.currentTimeMillis()))
    }

    suspend fun write(history: JSONArray) = SessionStore.locked(context) { db -> writeLocked(db, history) }

    fun committed(db: SQLiteDatabase, receipt: JSONObject) {
        check(db.inTransaction()) { "Task receipt must commit with its business changes" }
        check(receipt.optString("status") == "committed")
        db.execSQL("UPDATE agent_task_session SET receipt=?,updated_at=? WHERE id=?",
            arrayOf(receipt.toString(), System.currentTimeMillis(), id))
        check(db.rawQuery("SELECT changes()", null).use { it.moveToFirst(); it.getInt(0) } == 1)
    }

    suspend fun complete() = SessionStore.locked(context) { db ->
        db.execSQL("DELETE FROM agent_task_session WHERE id=?", arrayOf(id))
        legacy.delete()
    }
}
