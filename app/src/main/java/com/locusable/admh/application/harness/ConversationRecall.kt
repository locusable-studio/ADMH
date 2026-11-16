package com.locusable.admh.application.harness

import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.agent.QueryWindow
import org.json.JSONArray
import org.json.JSONObject

internal object ConversationRecall {
    private val eventTime = """COALESCE(json_extract(e.payload, '$.at'),
        (SELECT json_extract(u.payload, '$.at') FROM harness_event u
         WHERE u.session_id=e.session_id AND u.position<=e.position AND json_extract(u.payload, '$.role')='user'
         ORDER BY u.position DESC LIMIT 1), r.created_at)""".trimIndent()

    fun query(db: SQLiteDatabase, session: String, args: JSONObject, range: QueryWindow): JSONObject {
        val position = args.optLong("event_position", 0)
        require(position >= 0)
        if (position > 0) {
            val offset = args.optInt("character_offset", 0)
            val (payload, time) = db.rawQuery("""
                SELECT e.payload, $eventTime FROM harness_event e JOIN harness_run r ON r.id=e.run_id WHERE e.position=?
            """.trimIndent(), arrayOf(position.toString())).use {
                require(it.moveToFirst()) { "历史事件不存在" }
                it.getString(0) to it.getLong(1)
            }
            require(offset in 0..payload.length)
            val end = minOf(payload.length.toLong(), offset.toLong() + 6000).toInt()
            return QueryWindow.annotate(JSONObject().put("status", "ok").put("event_position", position)
                .put("at", time).put("time_basis", if (JSONObject(payload).has("at")) "event" else "turn_or_run")
                .put("content", payload.substring(offset, end)).put("next_offset", end).put("has_more", end < payload.length), range)
        }
        val offset = args.optInt("offset", 0)
        val query = args.optString("query")
        require(offset in 0..100_000 && query.length <= 300)
        val where = if (query.isBlank()) "e.session_id = ?" else "instr(e.payload, ?) > 0"
        val parameter = if (query.isBlank()) session else query
        val events = JSONArray()
        db.rawQuery("""
            SELECT e.position, e.session_id, e.payload, $eventTime AS event_at
            FROM harness_event e JOIN harness_run r ON r.id=e.run_id
            WHERE $where AND $eventTime>=CAST(? AS INTEGER) AND $eventTime<CAST(? AS INTEGER)
            ORDER BY e.position DESC LIMIT 21 OFFSET ?
        """.trimIndent(), arrayOf(parameter, range.after.toString(), range.before.toString(), offset.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                val payload = cursor.getString(2)
                events.put(JSONObject().put("position", cursor.getLong(0)).put("session_id", cursor.getString(1))
                    .put("at", cursor.getLong(3)).put("time_basis", if (JSONObject(payload).has("at")) "event" else "turn_or_run")
                    .put("event", payload.take(3000)).put("truncated", payload.length > 3000))
            }
        }
        val more = events.length() > 20
        if (more) events.remove(20)
        return JSONObject().put("status", "ok").put("events", events).put("has_more", more).put("next_offset", offset + events.length())
    }
}
