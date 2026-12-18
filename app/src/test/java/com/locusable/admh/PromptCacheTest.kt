package com.locusable.admh

import com.locusable.admh.ai.*
import com.locusable.admh.application.agent.StructuredResultTool
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.application.memory.BlockLinker
import com.locusable.admh.application.memory.EventReview
import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.ReviewRange
import com.locusable.admh.data.memory.ReviewSnapshot
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.prompts.AppPrompts
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PromptCacheTest {
    private val result = StructuredResultTool("answer_journal", "回答", AppPrompts.Journal.answer, JsonSchema.obj()) { Unit }
    private val astra = AiConfig(model = "gpt-6.3-astra")
    private fun input(text: String) = JSONArray().put(JSONObject().put("role","user").put("content",text))
    private fun call(name: String, step: Int = 0): String {
        val item = JSONObject().put("type","function_call").put("name",name)
            .put("call_id","call-$step").put("arguments","{}")
        return JSONObject().put("status","completed").put("output",JSONArray().put(item)).toString()
    }

    @Test fun onlySupportedModelsGetDeveloperPrefix() = runBlocking {
        for (config in listOf(astra, AiConfig(model="gpt-6-luna"), AiConfig(model="gpt-5.4"))) {
            val prefixes = mutableSetOf<String>()
            for (question in listOf("周一的安排","周二的安排")) {
                val messages = input(question)
                runTaskAgent(config,messages,result,request={ _,_,body ->
                    assertFalse(body.has("instructions"))
                    val sent = body.getJSONArray("input")
                    val prefix = sent.getJSONObject(0)
                    assertEquals("developer",prefix.getString("role"))
                    assertTrue(prefix.getString("content").contains("禁止添加任何免责声明"))
                    assertTrue(prefix.getString("content").contains("缺失或无法确定的细节直接省略"))
                    assertFalse(prefix.toString().contains(question))
                    prefixes.add(prefix.toString())
                    assertEquals(question,sent.getJSONObject(1).getString("content"))
                    assertEquals("admh-answer_journal",body.getString("prompt_cache_key"))
                    call(result.id)
                })
                assertEquals(1,messages.length())
            }
            assertEquals(1,prefixes.size)
        }
        for (config in listOf(AiConfig(model="gpt-4o"), AiConfig("https://api.deepseek.com",model="deepseek-chat"),
            AiConfig("https://example.org/v1",model="gpt-6.3-astra"))) {
            runTaskAgent(config,input("问题"),result,request={ _,_,body ->
                assertEquals("user",body.getJSONArray("input").getJSONObject(0).getString("role"))
                assertTrue(body.getString("instructions").contains("禁止添加任何免责声明"))
                assertTrue(body.getString("instructions").contains("缺失或无法确定的细节直接省略"))
                assertEquals("required",body.getString("tool_choice"))
                if (config.provider != AiProvider.OPENAI) assertFalse(body.has("prompt_cache_key"))
                call(result.id)
            })
        }
    }

    @Test fun fixedCatalogDoesNotAuthorizeHiddenTools() = runBlocking {
        var planned = false
        var hiddenCalls = 0
        val tools = mapOf(
            "hidden" to ToolDefinition(JsonSchema.obj(),"受限工具") { hiddenCalls++; JSONObject() },
            "plan" to ToolDefinition(JsonSchema.obj(),"规划") { planned=true; JSONObject() },
            "read" to ToolDefinition(JsonSchema.obj(),"查找") { JSONObject() }
        )
        val requests = mutableListOf<JSONObject>()
        val sequence = listOf("plan","hidden","read",result.id)
        runTaskAgent(astra,input("多项请求"),result,tools=tools,maxRequests=sequence.size,
            availableTools={ listOf("read") }, requiredTool={ "plan".takeUnless { planned } },
            request={ _,_,body ->
                val index = requests.size
                requests.add(body)
                val choice = body.getJSONObject("tool_choice")
                assertEquals("allowed_tools",choice.getString("type"))
                assertEquals("required",choice.getString("mode"))
                val names = choice.getJSONArray("tools")
                val expected = when(index) {
                    0 -> listOf("plan")
                    sequence.lastIndex -> listOf(result.id)
                    else -> listOf(result.id,"read")
                }
                assertEquals(expected,List(names.length()) { names.getJSONObject(it).getString("name") })
                call(sequence[index],index)
            })
        assertEquals(0,hiddenCalls)
        assertEquals(sequence.size,requests.size)
        assertEquals(1,requests.map { it.getJSONArray("tools").toString() }.distinct().size)
        for ((before,after) in requests.zipWithNext()) {
            val prior = before.getJSONArray("input")
            val next = after.getJSONArray("input")
            for (i in 0 until prior.length()) assertEquals(prior.get(i).toString(),next.get(i).toString())
        }
    }

    @Test fun compatibilityRetryKeepsScopeAndNeverRetriesRateLimits() = runBlocking {
        val hidden = mapOf("hidden" to ToolDefinition(JsonSchema.obj(),"受限工具") { JSONObject() })
        for (failure in listOf(AiHttpException(400,"unsupported","unsupported_parameter"),
            AiHttpException(422,"unsupported"),RequestContextLimitException(),AiHttpException(429,"limit"))) {
            var calls=0
            val attempt=runCatching {
                runTaskAgent(astra,input("问题"),result,tools=hidden,availableTools={ emptyList() },
                    request={ _,_,body ->
                        if (calls++ == 0) throw failure
                        assertEquals(1,body.getJSONArray("tools").length())
                        assertEquals("required",body.getString("tool_choice"))
                        assertEquals(failure is RequestContextLimitException,
                            body.getJSONArray("input").getJSONObject(0).getString("role")=="developer")
                        call(result.id)
                    })
            }
            if (failure is AiHttpException && failure.status==429) {
                assertSame(failure,attempt.exceptionOrNull())
                assertEquals(1,calls)
            } else {
                attempt.getOrThrow()
                assertEquals(2,calls)
            }
        }
    }

    @Test fun stableSchemasStillEnforceActualBatchBoundaries() = runBlocking {
        val range=ReviewRange("root",1,2,1,2)
        val rows=List(2) { MemorySegment("row$it","session",1,2,"示例") }
        val block=JournalBlock("root",1,"note","事件","",null,emptySet(),false,1)
        val snapshot=ReviewSnapshot(listOf(range),listOf(block),mapOf("root" to setOf("row0","row1")),rows)
        val early=EventReview.tool(snapshot,1)
        val later=EventReview.tool(snapshot,2)
        assertEquals(early.schema.toString(),later.schema.toString())
        val args=JSONObject("""{"events":[{"roots":[0],"people":[],"title":"事件","body":"","topics":[{"sources":[1],"people":[],"title":"议题","body":""}]}]}""")
        assertTrue(runCatching { early.prepare(args) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(setOf("row1"),later.prepare(args).single().topics.single().sources)
        val small=BlockLinker.tool(listOf("a","b"),mapOf("b" to listOf("a")))
        val large=BlockLinker.tool(listOf("a","b","c"),mapOf("b" to listOf("a"),"c" to listOf("a")))
        assertEquals(small.schema.toString(),large.schema.toString())
        val links=JSONObject("""{"links":[{"source":1,"targets":[0]}]}""")
        assertEquals(1,small.prepare(links).size)
        assertTrue(runCatching { large.prepare(links) }.exceptionOrNull() is IllegalArgumentException)
    }
}
