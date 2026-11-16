package com.locusable.admh

import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.harness.ConversationHistory
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ConversationHistoryTest {
    @Test fun historyPagesExcludeToolsAndKeepStableCursorWhenNewMessagesArrive() {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE harness_event(position INTEGER PRIMARY KEY,session_id TEXT,payload TEXT)")
            fun insert(position: Int, role: String, hidden: Boolean = false, session: String = "chat") {
                val event = JSONObject().put("role", role).put("content", "重复内容")
                if (hidden) event.put("responseItems", JSONArray())
                db.execSQL("INSERT INTO harness_event VALUES(?,?,?)", arrayOf<Any>(position, session, event.toString()))
            }
            for (i in 1..60) insert(i, if (i % 2 == 0) "assistant" else "user")
            insert(61, "tool")
            insert(62, "assistant", hidden = true)
            insert(63, "user", session = "another")
            val latest = ConversationHistory.page(db, "chat")
            assertEquals((36L..60L).toList(), latest.messages.map { it.position })
            assertTrue(latest.hasOlder)
            insert(64, "assistant")
            val older = ConversationHistory.page(db, "chat", before = latest.messages.first().position)
            assertEquals((11L..35L).toList(), older.messages.map { it.position })
            val earliest = ConversationHistory.page(db, "chat", before = older.messages.first().position)
            assertEquals((1L..10L).toList(), earliest.messages.map { it.position })
            assertFalse(earliest.hasOlder)
            val refreshed = ConversationHistory.page(db, "chat", oldest = older.messages.first().position)
            assertEquals((11L..60L).toList() + 64L, refreshed.messages.map { it.position })
            assertTrue(refreshed.hasOlder)
        }
    }
}
