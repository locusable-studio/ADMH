package com.locusable.admh.data.memory

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject

/** The chat has one active head. Stale drivers cannot publish a receipt after a stop or replacement. */
internal data class ChatLog(val questionId: Long, val sequence: Long) {
    data class Event(val kind: String, val data: JSONObject)

    fun append(db: SQLiteDatabase, kind: String, data: JSONObject = JSONObject()): ChatLog {
        check(db.inTransaction())
        check(head(db) == this) { "Chat changed" }
        return insert(db,questionId,kind,data)
    }

    fun events(db: SQLiteDatabase): List<Event> = db.rawQuery(
        "SELECT kind,payload FROM journal_chat_event WHERE question_id=? ORDER BY ID",
        arrayOf(questionId.toString())).use { cursor ->
        buildList { while (cursor.moveToNext()) add(Event(cursor.getString(0),JSONObject(cursor.getString(1)))) }
    }

    companion object {
        private fun insert(db: SQLiteDatabase, id: Long, kind: String, data: JSONObject): ChatLog {
            val row = ContentValues().apply {
                put("question_id",id)
                put("kind",kind)
                put("payload",data.toString())
            }
            return ChatLog(id,db.insertOrThrow("journal_chat_event",null,row))
        }

        fun start(db: SQLiteDatabase, questionId: Long, state: JSONObject): ChatLog {
            check(db.inTransaction())
            head(db)?.append(db,"superseded")
            return insert(db,questionId,"start",state)
        }

        fun head(db: SQLiteDatabase): ChatLog? = db.rawQuery(
            "SELECT question_id,ID,kind FROM journal_chat_event ORDER BY ID DESC LIMIT 1",null
        ).use {
            if (!it.moveToFirst() || it.getString(2) in setOf("end","stopped","superseded")) null
            else ChatLog(it.getLong(0),it.getLong(1))
        }
    }
}
