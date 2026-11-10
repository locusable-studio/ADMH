package com.locusable.cuip

import com.locusable.cuip.domain.card.LedgerEntry
import com.locusable.cuip.domain.card.ledgerAmountFromText
import java.math.BigDecimal
import org.junit.Assert.*
import org.junit.Test

class LedgerAmountTest {
    @Test fun decimalAndSpokenAmountsRemainExact() {
        mapOf("30元" to "30", "￥1,280.50" to "1280.50", "三十五元" to "35", "三十元五角" to "30.5",
            "三十点五元" to "30.5", "1.5万元" to "15000", "一百零五元" to "105", "五分" to "0.05").forEach { (text, expected) ->
            assertEquals(text, 0, BigDecimal(expected).compareTo(ledgerAmountFromText(text)))
        }
        for (text in listOf("大概30元", "30到50元", "花了不少", "三块五", "一百二元")) assertNull(text, ledgerAmountFromText(text))
    }

    @Test fun requiredFieldsAndDisplayDoNotAllowIncompleteEntries() {
        assertEquals("−¥30.00", LedgerEntry("30", "expense").amountLabel)
        assertEquals("+USD 80.50", LedgerEntry("80.50", "income", "USD").amountLabel)
        for (amount in listOf("", "0", "-10", "1.234", "NaN", "1e3")) {
            assertTrue(amount, runCatching { LedgerEntry(amount, "expense") }.isFailure)
        }
        assertTrue(runCatching { LedgerEntry("30", "transfer") }.isFailure)
        assertTrue(runCatching { LedgerEntry("30", "income", "???") }.isFailure)
    }

    @Test fun evidenceRequiresWholeAmountAndAllowsSentencePunctuation() {
        for ((original, evidence) in listOf("花了130元" to "30元", "花了1,230元" to "230元", "花了30.50元" to "50元", "花了三百元" to "百元", "花了30万元" to "30", "花了30元五角" to "30元")) {
            assertFalse(original, com.locusable.cuip.domain.card.hasCompleteAmountEvidence(original, evidence))
        }
        for ((original, evidence) in listOf("花了30元，买了书" to "30元", "收入130元，另收入30元。" to "30元", "花了三十五元。" to "三十五元")) {
            assertTrue(original, com.locusable.cuip.domain.card.hasCompleteAmountEvidence(original, evidence))
        }
    }
}
