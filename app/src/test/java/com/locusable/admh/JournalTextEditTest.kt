package com.locusable.admh

import com.locusable.admh.application.memory.entryUpdate
import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.JournalChange
import com.locusable.admh.data.memory.JournalReplacement
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class JournalTextEditTest {
    private val original = JournalBlock("a",1,"note","小林的原型","  小林：**定稿**。\n小林发给小李。  ",null,emptySet(),false,0)
    private fun parse(rows: String) = entryUpdate(original,JSONObject().put("replacements",JSONArray("[$rows]")))

    @Test fun positionsReferToOriginalEvenWhenNewWordsAlsoMatch() {
        val edit = parse("""
            {"field":"title","before":"小林","after":"小琳"},
            {"field":"body","before":"小林","after":"小李","all":true},
            {"field":"body","before":"小李","after":"小赵"}
        """)
        assertEquals("小琳的原型",edit.newTitle)
        assertEquals("  小李：**定稿**。\n小李发给小赵。  ",edit.newBody)
    }

    @Test fun titleAndBodyCanBeEditedIndependentlyAndLiterally() {
        val title = parse("""{"field":"title","before":"的","after":""}""")
        assertEquals("小林原型",title.newTitle)
        assertEquals(original.body,title.newBody)
        val body = parse("""{"field":"body","before":"小林发给","after":"小琳发给"}""")
        assertEquals(original.title,body.newTitle)
        assertEquals("  小林：**定稿**。\n小琳发给小李。  ",body.newBody)
        assertEquals(original.body,entryUpdate(original,JSONObject().put("title","新标题")).newBody)
        assertNull(JournalChange(original,null).newTitle)
    }

    @Test fun missingAmbiguousOverlappingAndUnsafeEditsAreRejected() {
        val one = """{"field":"body","before":"定稿","after":"终稿"}"""
        val bad = listOf(one.replace("定稿","小林"),
            one.replace("定稿","原型"),one.replace("定稿",""),one.replace("终稿","定稿"),
            one.replace("body","value"),"$one,$one",
            """{"field":"title","before":"小林的原型","after":""}""")
        for (rows in bad) assertTrue(rows,runCatching { parse(rows) }.exceptionOrNull() is IllegalArgumentException)
        assertThrows(IllegalArgumentException::class.java) {
            entryUpdate(original,JSONObject().put("replacements",JSONArray("[$one]")).put("body","新内容"))
        }
        val huge = JournalReplacement("body","小林","长".repeat(2000),true)
        assertThrows(IllegalArgumentException::class.java) { JournalChange.replace(original,listOf(huge)) }
    }
}
