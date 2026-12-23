package com.locusable.admh

import com.locusable.admh.application.memory.JournalSkills
import com.locusable.admh.application.memory.JournalToolCatalog
import com.locusable.admh.application.memory.JournalTurn
import com.locusable.admh.tools.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class JournalToolCatalogTest {
    private fun catalog(): JournalToolCatalog {
        val core = setOf("read_journal","search_journal","search_sources","read_source","search_entities",
            "resolve_datetime","resolve_search_date_range")
        val definitions = (core + JournalToolCatalog.directory.keys).associateWith {
            ToolDefinition(JsonSchema.obj(), "test") { JSONObject() }
        }
        return JournalToolCatalog(definitions) {}
    }

    private fun JournalToolCatalog.step() = ToolStep(JSONArray(available().map {
        val tool = tools.getValue(it)
        ToolSpec(it,tool.schema,tool.description).responsesSchema()
    }))

    @Test fun onlyThePlanningSkillCanActivateThePlanner() = runBlocking {
        val chat = catalog()
        val call = ToolCall("plan",JournalTurn.PLAN,JSONObject())
        val initial = chat.step()
        val loader = chat.tools.getValue("load_tools")
        assertFalse(loader.description.contains(JournalTurn.PLAN))
        val denied = runCatching { loader.execute(JSONObject().put("names",JSONArray().put(JournalTurn.PLAN))) }
        assertTrue(denied.exceptionOrNull()?.message.orEmpty().contains("task_planning"))
        val skill = chat.tools.getValue("skill")
        skill.execute(JSONObject().put("name","entity_linking"))
        val before = chat.available()
        assertFalse(JournalTurn.PLAN in before)
        val loaded = skill.execute(JSONObject().put("name","task_planning"))
        assertEquals(before + JournalTurn.PLAN,chat.available())
        assertEquals(JournalTurn.PLAN,loaded.getJSONArray("available").getString(0))
        val instructions = loaded.getString("content")
        assertTrue(instructions.contains(JournalTurn.PLAN))
        assertFalse(JournalSkills.instructions("answer_journal").contains(instructions))
        assertThrows(IllegalArgumentException::class.java) { initial.admit(call) }
        chat.step().admit(call)
        assertFalse(JournalTurn.PLAN in catalog().available())
    }

    @Test fun skillAddsOnlyItsToolsForTheNextRequestAndKeepsThePrefixStable() = runBlocking {
        val chat = catalog()
        val initial = chat.available()
        assertEquals(9, initial.size)
        val step = chat.step()
        val rename = ToolCall("rename","update_entity",JSONObject())
        assertThrows(IllegalArgumentException::class.java) { step.admit(rename) }
        val skill = chat.tools.getValue("skill")
        val args = JSONObject().put("name","entity_correction")
        val result = skill.execute(args)
        assertTrue(result.getJSONArray("available").toString().contains("update_entity"))
        val loaded = chat.available()
        assertEquals(initial,loaded.take(initial.size))
        assertEquals(9,loaded.size - initial.size)
        assertThrows(IllegalArgumentException::class.java) { step.admit(rename) }
        chat.step().admit(rename)
        assertFalse("undo_changes" in loaded)
        skill.execute(args)
        assertEquals(loaded,chat.available())
        assertEquals(initial,catalog().available())
    }

    @Test fun directLoadsAreAtomicAndDeduplicatedAcrossSkills() = runBlocking {
        val chat = catalog()
        val initial = chat.available()
        val loader = chat.tools.getValue("load_tools")
        suspend fun load(vararg names: String) = loader.execute(JSONObject().put("names",JSONArray(names.toList())))
        assertTrue(runCatching { load("merge_entities","nonexistent") }.isFailure)
        assertEquals(initial,chat.available())
        assertTrue(runCatching { load("search_changes","undo_changes") }.isFailure)
        assertEquals(initial, chat.available())
        chat.tools.getValue("skill").execute(JSONObject().put("name","change_history"))
        load("undo_changes","search_changes","undo_changes")
        assertEquals(initial + listOf("search_changes","undo_changes"), chat.available())
        chat.tools.getValue("skill").execute(JSONObject().put("name","change_history"))
        assertEquals(initial.size+2,chat.available().size)
    }

    @Test fun editableRecordsExposeTheSameOperations() {
        val names = catalog().tools.keys
        for ((type, plural) in mapOf("journal" to "journal", "todo" to "todos", "subtopic" to "subtopics",
            "entity" to "entities", "category" to "categories", "highlight_word" to "highlight_words")) {
            assertTrue(type, "search_$plural" in names)
            for (op in listOf("read", "create", "update", "delete")) assertTrue(type, "${op}_$type" in names)
        }
        assertFalse(names.any { it.startsWith("batch_") || it == "change_highlight_word" || it == "rename_entity" })
    }

    @Test fun everyDeferredToolCanBeDiscoveredThroughASkill() = runBlocking {
        val chat = catalog()
        val skill = chat.tools.getValue("skill")
        val skills = skill.schema.getJSONObject("properties").getJSONObject("name").getJSONArray("enum")
        for (index in 0 until skills.length()) {
            skill.execute(JSONObject().put("name",skills.getString(index)))
        }
        assertEquals(chat.tools.keys,chat.available().toSet())
    }
}
