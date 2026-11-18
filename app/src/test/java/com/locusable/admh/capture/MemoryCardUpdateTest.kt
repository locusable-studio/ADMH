package com.locusable.admh.capture

import com.locusable.admh.tools.canonicalJson
import com.locusable.admh.domain.memory.MemoryCardUpdate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MemoryCardUpdateTest {
    private fun previous() = JSONObject("""{"id":"old","category":"todo","text":"原内容","revision":2,"createdAt":10,"reminderAt":100,"reminderState":"scheduled","colorIndex":3,"memorySources":["a"]}""")
    private fun draft(old: JSONObject) = JSONObject("""{"category":"todo","text":"更新内容","reminderText":"更新内容","reminderAt":0,"reminderState":"none","memorySources":["a","b"]}""")
        .put("_expected", canonicalJson(old))

    @Test fun mergesContentAndSourcesWithoutChangingReminderOrIdentity() {
        val old = previous()
        val result = MemoryCardUpdate.merge(old, draft(old))
        assertEquals("更新内容", result.getString("text"))
        assertEquals("old", result.getString("id"))
        assertEquals(100, result.getLong("reminderAt"))
        assertEquals("scheduled", result.getString("reminderState"))
        assertEquals(10, result.getLong("createdAt"))
        assertEquals(3, result.getInt("colorIndex"))
        assertEquals(3, result.getInt("revision"))
        assertEquals("""["a","b"]""", result.getJSONArray("memorySources").toString())
        assertFalse(result.has("_expected"))
        assertEquals("原内容", old.getString("text"))
    }

    @Test fun clearsObsoleteSuggestionWithoutCancellingConfirmedReminder() {
        val old = previous().put("suggestedReminderAt", 150)
        val result = MemoryCardUpdate.merge(old, draft(old).put("suggestedReminderAt", 0))
        assertEquals(0, result.getLong("suggestedReminderAt"))
        assertEquals(100, result.getLong("reminderAt"))
        assertEquals("scheduled", result.getString("reminderState"))
    }

    @Test fun retainsSuggestionWhenDraftDoesNotTouchIt() {
        val old = previous().put("suggestedReminderAt", 150)
        val result = MemoryCardUpdate.merge(old, draft(old))
        assertEquals(150, result.getLong("suggestedReminderAt"))
    }

    @Test fun rejectsConcurrentEdits() {
        val old = previous()
        val patch = draft(old)
        old.put("text", "用户刚修改")
        assertTrue(runCatching { MemoryCardUpdate.merge(old, patch) }.isFailure)
    }

    @Test fun rejectsCategoryChanges() {
        val old = previous()
        assertTrue(runCatching { MemoryCardUpdate.merge(old, draft(old).put("category", "note")) }.isFailure)
    }
}
