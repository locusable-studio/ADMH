package com.locusable.admh.data.session

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject

internal data class HistoryMessage(val position: Long, val text: String, val fromUser: Boolean, val at: Long = 0L,
    val responseCompleted: Boolean = false)
internal data class HistoryPage(val messages: List<HistoryMessage>, val hasOlder: Boolean)

internal object ConversationHistory {
    const val PAGE_SIZE = 25
    private const val visible = """(json_extract(payload,'$.role')='user' OR
        (json_extract(payload,'$.role')='assistant' AND json_type(payload,'$.responseItems') IS NULL))
        AND length(trim(COALESCE(json_extract(payload,'$.content'),'')))>0"""

    fun page(db: SQLiteDatabase, session: String, before: Long = Long.MAX_VALUE, oldest: Long? = null): HistoryPage {
        val condition = if (oldest == null) "position<?" else "position>=?"
        val limit = if (oldest == null) "LIMIT ${PAGE_SIZE + 1}" else ""
        val rows = db.rawQuery("SELECT position,payload FROM harness_event WHERE session_id=? AND $condition AND $visible ORDER BY position DESC $limit",
            arrayOf(session, (oldest ?: before).toString())).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val event = JSONObject(cursor.getString(1))
                    add(HistoryMessage(cursor.getLong(0), event.getString("content"), event.getString("role") == "user",
                        event.optLong("at"), event.optBoolean("responseCompleted")))
                }
            }
        }
        val selected = if (oldest == null) rows.take(PAGE_SIZE) else rows
        val hasOlder = if (oldest == null) rows.size > PAGE_SIZE else db.rawQuery(
            "SELECT 1 FROM harness_event WHERE session_id=? AND position<? AND $visible LIMIT 1",
            arrayOf(session, oldest.toString())).use { it.moveToFirst() }
        return HistoryPage(selected.reversed(), hasOlder)
    }
}
