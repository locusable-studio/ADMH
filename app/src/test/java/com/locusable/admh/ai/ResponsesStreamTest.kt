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
