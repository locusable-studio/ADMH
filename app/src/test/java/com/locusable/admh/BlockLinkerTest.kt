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
        val tool = BlockLinker.tool(mapOf("B3" to "a","B8" to "b","B13" to "c"),mapOf("c" to listOf("b"),"b" to listOf("a")))
        suspend fun submit(rows: String) = tool.prepare(JSONObject("""{"links":[$rows]}"""))
        val last = """{"source":"B13","targets":["B8"]}"""
        val skip = """{"source":"B8","targets":[]}"""
        assertEquals(setOf(BlockLink("c","b")),submit("$last,$skip"))
        for (invalid in listOf(last,"$last,$last", """$skip,{"source":"B13","targets":["B3"]}""",
            """$skip,{"source":"B13","targets":["B8","B8"]}""", """$skip,{"source":"B13","targets":["B13"]}""",
            """$skip,{"source":"B3","targets":["B8"]}""", """$skip,{"source":"B13","targets":["B99"]}""")) {
            assertTrue(invalid,runCatching { submit(invalid) }.isFailure)
        }
        assertEquals(TokenUsageCategory.BLOCK_LINKS,TokenUsageCategory.fromPurpose("background:link_blocks"))
    }
}
