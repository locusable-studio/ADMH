package com.locusable.admh.ui.cards

import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.card.MeasurementEntry
import com.locusable.admh.domain.card.LedgerEntry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class CardPresentationTest {
    private val note = CardRecord("note", File("unused"), "项目进展\n预算待确认", 1, title = "项目进展")

    @Test fun repeatedNoteHeadingIsSuppressedWithoutChangingBody() {
        assertEquals("", cardHeading(note))
        assertEquals("阶段总结", cardHeading(note.copy(title = "阶段总结")))
        assertEquals("项目进展\n预算待确认", note.text)
    }

    @Test fun measurementKeepsPersonContextButDoesNotRepeatMetric() {
        val measurement = note.copy(category = "measurement", measurementEntry = MeasurementEntry("体重", "65", "kg"))
        assertEquals("", cardHeading(measurement.copy(title = "体重")))
        assertEquals("小明的体重", cardHeading(measurement.copy(title = "小明的体重", text = "小明的体重")))
    }

    @Test fun ledgerKeepsExplanationsAndDisplaysExactDuplicateOnlyOnce() {
        val ledger = note.copy(category = "ledger", ledgerEntry = LedgerEntry("30", "expense"), title = "午餐", text = "午餐")
        assertEquals("", cardHeading(ledger))
        assertEquals("午餐", ledgerSupportingText(ledger))
        assertEquals("", ledgerSupportingText(ledger.copy(text = "−¥30.00")))
        assertEquals("包含配送费", ledgerSupportingText(ledger.copy(text = "包含配送费")))
    }
}
