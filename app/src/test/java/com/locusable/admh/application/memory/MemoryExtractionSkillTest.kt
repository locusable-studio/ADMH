package com.locusable.admh.application.memory

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class MemoryExtractionSkillTest {
    @Test fun comparisonCardKeepsEvidenceAndLeavesFullRecordIntact() {
        val source = JSONObject()
            .put("title", "钥匙")
            .put("text", "钥匙在抽屉")
            .put("category", "item")
            .put("createdAt", 123L)
            .put("reminderState", "none")
            .put("memorySources", JSONArray().put("source"))
            .put("items", JSONArray().put(JSONObject()
                .put("name", "钥匙").put("location", "抽屉").put("symbol", "key")))
            .put("colorIndex", 3)
            .put("revision", 4)
        val original = source.toString()

        val card = MemoryExtractionSkill.comparisonCard("existing", source)

        assertEquals("existing", card.getString("id"))
        for (field in listOf("title", "text", "category", "createdAt", "reminderState", "memorySources")) {
            assertEquals(source.get(field), card.get(field))
        }
        assertFalse(card.has("colorIndex"))
        assertFalse(card.has("revision"))
        val item = card.getJSONArray("items").getJSONObject(0)
        assertEquals("钥匙", item.getString("name"))
        assertEquals("抽屉", item.getString("location"))
        assertFalse(item.has("symbol"))
        assertEquals(original, source.toString())
    }
}
