package com.locusable.admh.tools

import com.locusable.admh.tools.ToolCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ToolsServiceTest {
    @Test fun unknownOrInvalidCallsCannotReachExecution() = runBlocking {
        val tools = ToolsService<JSONObject>()
        var writes = 0
        tools.register("write", ToolDefinition(JsonSchema.obj("text" to JsonSchema.string())) { writes++; it })
        for (call in listOf(ToolCall("a", "unknown", JSONObject()), ToolCall("b", "write", JSONObject()))) {
            try { tools.execute(call); fail("must reject") } catch (_: IllegalArgumentException) { }
            catch (_: ToolValidationException) { }
        }
        assertEquals(0, writes)
        tools.execute(ToolCall("c", "write", JSONObject().put("text", "valid")))
        assertEquals(1, writes)
    }

    @Test fun registrationIsScopedAndDuplicateNamesAreRejected() {
        val first = ToolsService<JSONObject>()
        first.register("read", ToolDefinition(JsonSchema.obj()) { it })
        assertThrows(IllegalStateException::class.java) { first.register("read", ToolDefinition(JsonSchema.obj()) { it }) }
        assertEquals(0, ToolsService<JSONObject>().schemas().length())
    }

    @Test fun cancellationIsNotConvertedIntoToolSuccess() = runBlocking {
        val tools = ToolsService<JSONObject>()
        tools.register("read", ToolDefinition(JsonSchema.obj()) { throw CancellationException("cancel") })
        try { tools.execute(ToolCall("a", "read", JSONObject())); fail("must cancel") }
        catch (_: CancellationException) { }
    }
}
