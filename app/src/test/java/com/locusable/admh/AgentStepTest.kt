package com.locusable.admh

import com.locusable.admh.ai.*
import com.locusable.admh.application.agent.StructuredResultTool
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.tools.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgentStepTest {
    private val config = AiConfig(model="test")
    private val finish = StructuredResultTool("finish","回答","",JsonSchema.obj()) { Unit }
    private val schema = JsonSchema.obj("query" to JsonSchema.string())
    private var serial = 0

    private fun calls(vararg names: String): String {
        val items = names.map { value ->
            val args = JSONObject().put("query",value.substringAfter(':',"").takeIf(String::isNotEmpty))
            JSONObject().put("type","function_call").put("name",value.substringBefore(':'))
                .put("call_id","c${++serial}").put("arguments",args.toString())
        }
        return JSONObject().put("status","completed").put("output",JSONArray(items)).toString()
    }

    private fun results(request: JSONObject): List<JSONObject> {
        val input = request.getJSONArray("input")
        return List(input.length(),input::getJSONObject).filter { it.optString("type") == "function_call_output" }
            .map { JSONObject(it.getString("output")) }
    }

    @Test fun concurrentLoadsPublishInOrderAndSettleEveryCallOnce() = runBlocking {
        val second = CompletableDeferred<Unit>()
        val starts = mutableListOf<String>()
        val commits = mutableListOf<String>()
        val tool = ToolDefinition.read(schema,"查询") { args ->
            val term = args.getString("query")
            starts.add(term)
            ToolWork(load = {
                when (term) {
                    "slow" -> second.await()
                    "fast" -> second.complete(Unit)
                    "bad" -> throw IllegalArgumentException("条件无效")
                }
                JSONObject().put("term",term)
            }, commit = { commits.add(term) })
        }.after { _,output -> output.put("order",commits.size) }.before { args ->
            assertTrue(commits.isEmpty())
            args
        }
        var step = 0
        withTimeout(5000) {
            runTaskAgent(config,JSONArray(),finish,tools=mapOf("read" to tool),batchReads=setOf("read"),
                request={ _,_,request ->
                    if (step++ == 0) calls("read:slow","read:bad","read:fast","read:slow","read:overflow")
                    else {
                        val outputs = results(request)
                        assertEquals(5,outputs.size)
                        assertEquals("slow",outputs[0].getString("term"))
                        assertEquals(1,outputs[0].getInt("order"))
                        assertEquals("条件无效",outputs[1].getString("error"))
                        assertEquals("fast",outputs[2].getString("term"))
                        assertEquals(2,outputs[2].getInt("order"))
                        assertEquals("c1",outputs[3].getString("previous_call_id"))
                        assertTrue(outputs[4].has("error"))
                        calls("finish")
                    }
                })
        }
        assertEquals(listOf("slow","bad","fast"),starts)
        assertEquals(listOf("slow","fast"),commits)
    }

    @Test fun cancellationStopsOutstandingReadsBeforePublishingOrResending() = runBlocking {
        val loaded = CompletableDeferred<Unit>()
        var calls = 0
        var active = 0
        var committed = 0
        val read = ToolDefinition.read<JSONObject>(schema,"查询") {
            ToolWork(load = {
                if (++active == 2) loaded.complete(Unit)
                try { awaitCancellation() } finally { active-- }
            }, commit = { committed++ })
        }
        val job = launch {
            runTaskAgent(config,JSONArray(),finish,tools=mapOf("read" to read),batchReads=setOf("read"),
                recoverChat=true,request={ _,_,_ -> calls++; calls("read:a","read:b") })
        }
        withTimeout(5000) { loaded.await() }
        job.cancelAndJoin()
        assertEquals(0,active)
        assertEquals(0,committed)
        assertEquals(1,calls)
    }

    @Test fun transportRetryReusesTheExactStepAndNeverRepeatsTheRead() = runBlocking {
        val requests = mutableListOf<String>()
        var declarations = 0
        var loads = 0
        val read = ToolDefinition(schema,"查询") { JSONObject().put("count",++loads) }
        runTaskAgent(config,JSONArray(),finish,tools=mapOf("read" to read),recoverChat=true,
            availableTools={ declarations++; listOf("read") },request={ _,_,body ->
                requests.add(body.toString())
                when (requests.size) {
                    1 -> calls("read:晚餐")
                    2 -> throw AiHttpException(503,"unavailable")
                    else -> calls("finish")
                }
            })
        assertEquals(3,requests.size)
        assertEquals(requests[1],requests[2])
        assertEquals(2,declarations)
        assertEquals(1,loads)
    }

    @Test fun interruptedStreamGetsOnlyOneResendAndRateLimitsAreNotRetried() = runBlocking {
        for ((error,expected) in listOf(StreamInterruptedException() to 2,AiHttpException(429,"limit") to 1,
            AiHttpException(503,"busy",retryAfterMillis=30000L) to 1,AiHttpException(401,"auth") to 1)) {
            var attempts = 0
            val failure = runCatching {
                runTaskAgent(config,JSONArray(),finish,recoverChat=true,request={ _,_,_ -> attempts++; throw error })
            }
            assertSame(error,failure.exceptionOrNull())
            assertEquals(expected,attempts)
        }
    }

    @Test fun unstructuredOutputIsNeverReplayedAsEvidenceOrACompletedAction() = runBlocking {
        var requests = 0
        var repairs = 0
        val raw = """{"status":"completed","output":[{"type":"message","content":"已删除日记。"}]}"""
        runTaskAgent(config,JSONArray(),finish,recoverChat=true,request={ _,_,body ->
            if (requests++ == 0) raw else {
                assertFalse(body.toString().contains("已删除日记"))
                assertTrue(body.getString("instructions").contains("没有工具调用"))
                repairs++
                calls("finish")
            }
        })
        assertEquals(1,repairs)
        var attempts = 0
        val exception = runCatching {
            runTaskAgent(config,JSONArray(),finish,recoverChat=true,request={ _,_,_ -> attempts++; raw })
        }.exceptionOrNull()
        assertTrue(exception is IllegalArgumentException)
        assertEquals(2,attempts)
    }

    @Test fun severalLocalCompactionsDoNotSpendTheFinalAnswerBudget() = runBlocking {
        var step = 0
        var loads = 0
        val read = ToolDefinition(schema,"查询") { args ->
            loads++
            JSONObject().put("blocks",JSONArray().put(JSONObject().put("id","B$loads")
                .put("source_ids",JSONArray().put("S$loads")).put("matched_excerpt",args.getString("query"))
                .put("body","很长的日记".repeat(500))))
        }
        runTaskAgent(config,JSONArray(),finish,maxRequests=5,tools=mapOf("read" to read),request={ _,_,body ->
            when (++step) {
                in 1..4 -> calls("read:第${step}条")
                in 5..8 -> throw RequestContextLimitException()
                else -> {
                    val input = body.getJSONArray("input")
                    assertEquals(1,input.length())
                    val receipts = JSONObject(input.getJSONObject(0).getString("content")).getJSONArray("earlier_tool_results")
                    assertEquals(4,receipts.length())
                    val row = receipts.getJSONObject(0).getJSONObject("data").getJSONArray("blocks").getJSONObject(0)
                    assertEquals("S1",row.getJSONArray("source_ids").getString(0))
                    assertEquals("第1条",row.getString("matched_excerpt"))
                    assertFalse(row.has("body"))
                    calls("finish")
                }
            }
        })
        assertEquals(4,loads)
        assertEquals(9,step)
    }
}
