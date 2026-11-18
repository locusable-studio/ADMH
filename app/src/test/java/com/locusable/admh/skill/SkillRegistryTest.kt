package com.locusable.admh.skill

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SkillRegistryTest {
    @Test fun catalogDoesNotInlineInstructionsAndLoadingIsExplicit() {
        val registry = SkillRegistry(listOf(SkillDefinition("records", "Manage records", "Full instructions")))
        val history = JSONArray()
        registry.publish(history)
        registry.publish(history)
        assertEquals(1, history.length())
        assertFalse(history.toString().contains("Full instructions"))
        assertEquals("Full instructions", registry.load("records").getString("content"))
        assertThrows(IllegalArgumentException::class.java) { registry.load("unknown") }
    }
}
