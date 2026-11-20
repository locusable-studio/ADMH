package com.locusable.admh.ai

import org.junit.Assert.*
import org.junit.Test

class ResponsesStreamTest {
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

}
