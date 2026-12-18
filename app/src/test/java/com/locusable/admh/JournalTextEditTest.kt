package com.locusable.admh

import com.locusable.admh.application.memory.JournalAgent
import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.JournalChange
import com.locusable.admh.data.memory.JournalReplacement
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class JournalTextEditTest {
    private val original = JournalBlock("a",1,"note","小林的原型","  小林：**定稿**。\n小林发给小李。  ",null,emptySet(),false,0)
    private fun parse(rows: String) = JournalAgent.parseChanges(JSONArray("[$rows]"),mapOf("a" to original))

    @Test fun positionsReferToOriginalEvenWhenNewWordsAlsoMatch() {
        val edit = parse("""
            {"id":"a","action":"replace","field":"title","before":"小林","after":"小琳"},
            {"id":"a","action":"replace","field":"body","before":"小林","after":"小李","all":true},
            {"id":"a","action":"replace","field":"body","before":"小李","after":"小赵"}
        """).single()
        assertEquals("小琳的原型",edit.newTitle)
        assertEquals("  小李：**定稿**。\n小李发给小赵。  ",edit.newBody)
    }

    @Test fun titleAndBodyCanBeEditedIndependentlyAndLiterally() {
        val title = parse("""{"id":"a","action":"replace","field":"title","before":"的","after":""}""").single()
        assertEquals("小林原型",title.newTitle)
        assertEquals(original.body,title.newBody)
        val body = parse("""{"id":"a","action":"replace","field":"body","before":"小林发给","after":"小琳发给"}""").single()
        assertEquals(original.title,body.newTitle)
        assertEquals("  小林：**定稿**。\n小琳发给小李。  ",body.newBody)
        assertEquals(original.body,parse("""{"id":"a","action":"rename","title":"新标题"}""").single().newBody)
        assertNull(parse("""{"id":"a","action":"delete","title":""}""").single().newTitle)
    }

    @Test fun missingAmbiguousOverlappingAndUnsafeEditsAreRejected() {
        val one = """{"id":"a","action":"replace","field":"body","before":"定稿","after":"终稿"}"""
        val bad = listOf(one.replace("\"a\"","\"unknown\""),one.replace("定稿","小林"),
            one.replace("定稿","原型"),one.replace("定稿",""),one.replace("终稿","定稿"),
            one.replace("body","value"),"$one,$one",
            """$one,{"id":"a","action":"delete","title":""}""",
            """{"id":"a","action":"replace","field":"title","before":"小林的原型","after":""}""")
        for (rows in bad) assertTrue(rows,runCatching { parse(rows) }.exceptionOrNull() is IllegalArgumentException)
        val huge = JournalReplacement("body","小林","长".repeat(2000),true)
        assertThrows(IllegalArgumentException::class.java) { JournalChange.replace(original,listOf(huge)) }
    }
}
