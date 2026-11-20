package com.locusable.admh.ai

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ResponsesStreamTest {
    @Test fun usageRecordContainsOnlyMeasurementsAndPurposeStaysLocal() {
        val request = JSONObject().put("model", "example").put("_usage_purpose", "conversation_tool_step")
            .put("input", "private prompt")
        val response = JSONObject("""{"status":"completed","output":[{"text":"private response"}],"usage":{"input_tokens":100,"output_tokens":20,"input_tokens_details":{"cached_tokens":40},"output_tokens_details":{"reasoning_tokens":5}}}""")
        val usage = ResponseUsage.entry(request, response)
        assertEquals("conversation_tool_step", usage.getString("purpose"))
        assertEquals(100, usage.getInt("inputTokens"))
        assertEquals(20, usage.getInt("outputTokens"))
        assertEquals(40, usage.getInt("cachedInputTokens"))
        assertEquals(5, usage.getInt("reasoningTokens"))
        assertFalse(usage.toString().contains("private"))
        assertFalse(ResponsesClient.requestBody(request).has("_usage_purpose"))
    }

    @Test fun previewsOnlyTextAndReturnsTheCompletedResponseWithFullToolArguments() {
        val input = """
            : keep-alive

            event: response.output_text.delta
            data: {"type":"response.output_text.delta","delta":"我先"}

            data: {"type":"response.function_call_arguments.delta","delta":"不可作为文字"}

            data: {"type":"response.output_text.delta",
            data: "delta":"确认一下"}

            data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"function_call","name":"ask_user","call_id":"ask","arguments":"{\"question\":\"哪一天？\"}"}]}}

        """.trimIndent() + "\n"
        val deltas = mutableListOf<String>()
        val body = ResponsesStream.read(input.byteInputStream(), {}, { deltas.add(it) })
        assertEquals(listOf("我先", "确认一下"), deltas)
        val call = ResponsesOutput.readTurn(body).calls.single()
        assertEquals("ask_user", call.name)
        assertEquals("哪一天？", call.arguments.getString("question"))
    }

    @Test fun reasoningSummaryIsSeparateFromReplyTextAndEncryptedReasoning() {
        val input = """
            data: {"type":"response.reasoning_summary_text.delta","delta":"核对日期"}

            data: {"type":"response.output_text.delta","delta":"已找到"}

            data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"reasoning","encrypted_content":"opaque","summary":[{"type":"summary_text","text":"核对日期"},{"type":"summary_text","text":"检查来源"}]},{"type":"message","content":[{"type":"output_text","text":"已找到"}]}]}}

        """.trimIndent() + "\n"
        val textDeltas = mutableListOf<String>()
        val summaryDeltas = mutableListOf<String>()
        val body = ResponsesStream.read(input.byteInputStream(), {}, textDeltas::add) { event ->
            summaryDeltas.add(event.getString("delta"))
        }
        assertEquals(listOf("已找到"), textDeltas)
        assertEquals(listOf("核对日期"), summaryDeltas)
        assertEquals("核对日期\n\n检查来源", ResponsesOutput.reasoningSummary(ResponsesOutput.readTurn(body).items))
    }

    @Test fun bailianReasoningTextStreamsAndSurvivesAnEmptySummary() {
        val input = """
            data: {"type":"response.reasoning_text.delta","delta":"核对日期"}

            data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"reasoning","summary":[],"content":[{"type":"reasoning_text","text":"核对日期"}]},{"type":"reasoning","summary":[{"type":"summary_text","text":"检查来源"}],"content":[{"type":"reasoning_text","text":"检查来源的过程"}]}]}}

        """.trimIndent() + "\n"
        val deltas = mutableListOf<String>()
        val body = ResponsesStream.read(input.byteInputStream(), {}, { error("Unexpected reply text") }) { event ->
            deltas.add(event.getString("delta"))
        }
        assertEquals(listOf("核对日期"), deltas)
        assertEquals("核对日期\n\n检查来源", ResponsesOutput.reasoningSummary(ResponsesOutput.readTurn(body).items))
    }

    @Test fun incompleteStreamReportsUsageBeforeRejectingOutput() {
        val input = """data: {"type":"response.incomplete","response":{"status":"incomplete","incomplete_details":{"reason":"max_output_tokens"},"usage":{"output_tokens":123}}}""" + "\n\n"
        var outputTokens = 0
        assertThrows(IllegalStateException::class.java) {
            ResponsesStream.read(input.byteInputStream(), {}, {}, onFailedResponse = {
                outputTokens = checkNotNull(it).getJSONObject("usage").getInt("output_tokens")
            })
        }
        assertEquals(123, outputTokens)
    }

    @Test fun incompleteOrDisconnectedStreamsDoNotReturnExecutableResponses() {
        for (ending in listOf(
            """data: {"type":"response.incomplete","response":{"status":"incomplete"}}""",
            "data: [DONE]",
        )) {
            val deltas = mutableListOf<String>()
            val input = """data: {"type":"response.output_text.delta","delta":"部分文本"}""" + "\n\n$ending\n\n"
            assertThrows(IllegalStateException::class.java) {
                ResponsesStream.read(input.byteInputStream(), {}, { deltas.add(it) })
            }
            assertEquals(listOf("部分文本"), deltas)
        }
    }
}
