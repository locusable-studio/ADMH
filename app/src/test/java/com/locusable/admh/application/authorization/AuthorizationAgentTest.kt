package com.locusable.admh.application.authorization

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.capture.toolResponse
import com.locusable.admh.domain.authorization.AuthorizationOutcome
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AuthorizationAgentTest {
    @Test fun authorizationUsesToolObservationAndCannotWriteChanges() = runBlocking {
        val commands = ArrayDeque(listOf(
            toolResponse("skill", JSONObject().put("name", "review_authorization")),
            toolResponse("review_authorization", JSONObject().put("outcome", "approve").put("explanation", "")),
            toolResponse("review_authorization", JSONObject().put("outcome", "revise").put("explanation", "用户仍在修改要求")),
            toolResponse("finish", JSONObject()),
        ))
        val input = JSONArray().put(JSONObject().put("role", "user").put("content", "先改一下标题"))
        var requests = 0
        val outcome = AuthorizationAgent.decide(AiConfig(model = "scripted"), JSONObject().put("id", "proposal"), input) { _, _, request ->
            requests++
            val tools = request.getJSONArray("tools")
            val names = (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }
            assertFalse("save_result" in names)
            assertFalse("apply_changes" in names)
            if (requests == 3) assertTrue(request.getJSONArray("input").toString().contains("error"))
            commands.removeFirst()
        }
        assertEquals(AuthorizationOutcome.REVISE, outcome)
        assertEquals(4, requests)
    }
}
