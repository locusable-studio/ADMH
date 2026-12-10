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

internal class ProcessingCheckpoint(private val context: Context, key: String, private val inputRevision: Long? = null) {
    val id = UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8)).toString()

    suspend fun read(): JSONArray? = SessionStore.locked(context) { db ->
        val encoded = readText(db, "history") ?: return@locked null
        val history = JSONArray(encoded)
        val receiptJson = readText(db, "receipt")
        val savedRevision = history.optJSONObject(0)?.takeIf { it.has("input_revision") }?.getLong("input_revision")
        if (savedRevision != null) history.remove(0)
        if (receiptJson == null && inputRevision != null && savedRevision != inputRevision) return@locked null
        receiptJson?.let { value ->
            val receipt = JSONObject(value)
            val tool = receipt.optString("tool")
            val callId = receipt.optString("call_id")
            if (tool.isNotBlank() && callId.isNotBlank()) {
                val recorded = (0 until history.length()).any {
                    val event = history.getJSONObject(it)
                    event.optString("role") == "tool" && event.optString("callId") == callId
                }
                if (!recorded) history.put(AgentTranscript.toolResult(callId, tool, receipt).put("terminal", true))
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

    suspend fun write(history: JSONArray) {
        val encoded = if (inputRevision == null) history.toString() else JSONArray()
            .put(JSONObject().put("input_revision", inputRevision)).apply {
                for (index in 0 until history.length()) put(history.getJSONObject(index))
            }.toString()
        SessionStore.locked(context, "ai-checkpoint") { db ->
            db.execSQL("INSERT INTO agent_task_session(id,history,updated_at) VALUES(?,?,?) ON CONFLICT(id) DO UPDATE SET history=excluded.history,updated_at=excluded.updated_at",
                arrayOf(id, encoded, System.currentTimeMillis()))
        }
    }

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
