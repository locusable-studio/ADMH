package com.locusable.admh

import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.application.conversation.ConversationRecall
import com.locusable.admh.domain.query.QueryWindow
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ConversationRecallTest {
    @Test fun dateFilterUsesLatestInputForUntimestampedRepliesAndDirectReadKeepsOldEvents() {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE harness_run(id TEXT PRIMARY KEY,created_at INTEGER)")
            db.execSQL("CREATE TABLE harness_event(position INTEGER PRIMARY KEY,session_id TEXT,run_id TEXT,payload TEXT)")
            db.execSQL("INSERT INTO harness_run VALUES('run',1)")
            fun event(position: Int, role: String, time: Long? = null) {
                val payload = JSONObject().put("role", role).put("content", "内容")
                if (time != null) payload.put("at", time)
                db.execSQL("INSERT INTO harness_event VALUES(?,'session','run',?)", arrayOf<Any>(position, payload.toString()))
            }
            event(1, "user", 10)
            event(2, "assistant")
            event(3, "user", 150)
            event(4, "assistant")
            event(5, "tool", 170)
            val range = QueryWindow(100, 200, "Asia/Shanghai", "explicit")
            val events = ConversationRecall.query(db, "session", JSONObject(), range).getJSONArray("events")
            assertEquals(3, events.length())
            assertEquals(5L, events.getJSONObject(0).getLong("position"))
            assertEquals(150L, events.getJSONObject(1).getLong("at"))
            val old = ConversationRecall.query(db, "session", JSONObject().put("event_position", 2), range)
            assertEquals(10L, old.getLong("at"))
            assertTrue(old.getBoolean("outside_query_range"))
        }
    }
}
