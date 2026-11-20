package com.locusable.admh.agent

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ContextTokensTest {
    @Test fun countsTokensInsteadOfCharacters() {
        assertEquals(2, ContextTokens.count("hello world"))
        val latin = "a".repeat(1000)
        val chinese = "汉".repeat(1000)
        assertEquals(latin.length, chinese.length)
        assertNotEquals(ContextTokens.count(latin), ContextTokens.count(chinese))
        assertTrue(ContextTokens.count(latin) < latin.length)
    }

    @Test fun clippingPreservesUnicodeAndTheRequestedTokenBound() {
        val text = "你好，世界。👨‍👩‍👧‍👦 Café résumé <|endoftext|> ".repeat(5)
        for (budget in 0..40) {
            val first = ContextTokens.take(text, budget)
            val last = ContextTokens.takeLast(text, budget)
            assertTrue(text.startsWith(first))
            assertTrue(text.endsWith(last))
            assertFalse(first.contains('\uFFFD'))
            assertFalse(last.contains('\uFFFD'))
            assertTrue(ContextTokens.count(first) <= budget)
            assertTrue(ContextTokens.count(last) <= budget)
        }
    }

    @Test fun oversizedTaskStillFitsBudgetAndKeepsLatestUserMessage() {
        val events = JSONArray().put(JSONObject().put("role", "user").put("content", "继续核对预算"))
        val remaining = "大量任务状态".repeat(SessionContext.TOKEN_BUDGET / 4)
        val task = JSONObject().put("goal", "整理").put("remaining", remaining)
        val context = SessionContext.build(events, task)
        assertTrue(ContextTokens.input(context) <= SessionContext.TOKEN_BUDGET)
        assertTrue(context.toString().contains("继续核对预算"))
        assertTrue(context.toString().contains("任务状态超出预算"))
        assertEquals(remaining, task.getString("remaining"))
    }
}
