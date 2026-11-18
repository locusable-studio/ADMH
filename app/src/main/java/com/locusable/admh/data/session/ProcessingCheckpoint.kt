package com.locusable.admh.data.session

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.agent.AgentTranscript
import com.locusable.admh.data.inTransaction
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal fun SQLiteDatabase.createTaskSessions() {
    execSQL("CREATE TABLE agent_task_session (id TEXT PRIMARY KEY NOT NULL, history TEXT NOT NULL DEFAULT '[]', receipt TEXT, updated_at INTEGER NOT NULL)")
}

internal class ProcessingCheckpoint(private val context: Context, key: String) {
    private val id = UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8)).toString()

    suspend fun read(): JSONArray? = SessionStore.locked(context) { db ->
        val encoded = readText(db, "history") ?: return@locked null
        val history = JSONArray(encoded)
        readText(db, "receipt")?.let { value ->
            val receipt = JSONObject(value)
            val pending = (history.length() - 1 downTo 0).map { history.getJSONObject(it) }
                .firstOrNull { it.has("pending_command") && JSONObject(it.getString("pending_command")).optString("tool") == "save_result" }
            if (pending != null) {
                val callId = pending.getString("pending_id")
                val recorded = (0 until history.length()).any {
                    history.getJSONObject(it).optString("callId") == callId && history.getJSONObject(it).optString("role") == "tool"
                }
                if (!recorded) history.put(AgentTranscript.toolResult(callId, "save_result", receipt))
            }
        }
        history
    }

    private fun readText(db: SQLiteDatabase, column: String): String? {
        require(column in setOf("history", "receipt"))
        val result = StringBuilder()
        val size = 32768
        var offset = 1
        while (true) {
            val part = db.rawQuery("SELECT substr($column,?,?) FROM agent_task_session WHERE id=?",
                arrayOf(offset.toString(), size.toString(), id)).use {
                if (!it.moveToFirst() || it.isNull(0)) return null
                it.getString(0)
            }
            result.append(part)
            val count = part.codePointCount(0, part.length)
            if (count < size) return result.toString()
            offset += count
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
    }
}
