package com.locusable.admh

import com.locusable.admh.domain.card.MemoryExtractionParser
import com.locusable.admh.domain.card.LedgerEntry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LedgerExtractionTest {
    private fun output(amount: String = "30", direction: String = "expense", evidence: String = "30元", person: String = "小王") =
        JSONObject().put("entry", LedgerEntry(amount, direction, people = listOf(person), items = listOf("书"))
            .toJson().put("amount_text", evidence)).toString()

    @Test fun extractsAndPersistsRequiredAndOptionalFields() {
        val entry = MemoryExtractionParser.parseLedger(output(), "给小王买书花了30元")
        assertEquals("expense", entry.direction)
        assertEquals(listOf("小王"), entry.people)
        assertEquals(listOf("书"), entry.items)
        assertEquals(entry, LedgerEntry.read(JSONObject().put("ledgerEntry", entry.toJson())))
        val minimal = LedgerEntry("50", "income")
        assertEquals(minimal, LedgerEntry.fromJson(minimal.toJson()))
    }

    @Test fun rejectsMissingOrInventedDetails() {
        for (body in listOf("""{"entry":null}""", output(amount = "300"), output(person = "小李"), output(evidence = "300元"),
            """{"entry":{"direction":"expense","currency":"CNY","people":[],"items":[]}}""")) {
            assertTrue(body, runCatching { MemoryExtractionParser.parseLedger(body, "给小王买书花了30元") }.isFailure)
        }
        assertNull(LedgerEntry.read(JSONObject("""{"ledgerEntry":{"amount":"30"}}""")))
    }

    @Test fun rejectsMultipleEntriesInsteadOfPickingOrCombiningThem() {
        val entry = JSONObject(output()).getJSONObject("entry")
        val multiple = JSONArray().put(entry).put(entry)
        for (body in listOf(JSONObject().put("entries", multiple), JSONObject().put("entry", multiple),
            JSONObject().put("entry", entry).put("entries", multiple))) {
            assertTrue(runCatching { MemoryExtractionParser.parseLedger(body.toString(), "给小王买书花了30元") }.isFailure)
        }
        assertNull(LedgerEntry.read(JSONObject().put("ledgerEntry", multiple)))
    }

    @Test fun rejectsAmountTakenFromInsideLargerNumber() {
        assertTrue(runCatching { MemoryExtractionParser.parseLedger(output(), "给小王买书花了130元") }.isFailure)
        assertTrue(runCatching { MemoryExtractionParser.parseLedger(output(), "给小王买书花了30元五角") }.isFailure)
    }
}
