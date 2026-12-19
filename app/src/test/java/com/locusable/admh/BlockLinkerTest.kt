package com.locusable.admh

import com.locusable.admh.application.memory.BlockLinker
import com.locusable.admh.data.memory.BlockLink
import com.locusable.admh.domain.usage.TokenUsageCategory
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BlockLinkerTest {
    @Test fun requiresOneExplicitDecisionPerSourceAndOnlyOfferedPairs() = runBlocking {
        val tool = BlockLinker.tool(listOf("a","b","c"),mapOf("c" to listOf("b"),"b" to listOf("a")))
        suspend fun submit(rows: String) = tool.prepare(JSONObject("""{"links":[$rows]}"""))
        val last = """{"source":2,"targets":[1]}"""
        val skip = """{"source":1,"targets":[]}"""
        assertEquals(setOf(BlockLink("c","b")),submit("$last,$skip"))
        for (invalid in listOf(last,"$last,$last", """$skip,{"source":2,"targets":[0]}""",
            """$skip,{"source":2,"targets":[1,1]}""", """$skip,{"source":2,"targets":[2]}""",
            """$skip,{"source":0,"targets":[1]}""", """$skip,{"source":2,"targets":[9]}""")) {
            assertTrue(invalid,runCatching { submit(invalid) }.isFailure)
        }
        assertEquals(TokenUsageCategory.BLOCK_LINKS,TokenUsageCategory.fromPurpose("background:link_blocks"))
    }
}
