package com.locusable.admh.application.intake

import com.locusable.admh.domain.card.CardRecord
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal object CardQueryResult {
    fun describe(card: CardRecord): String = when (card.category) {
        "item" -> card.items.filter { !it.archived }.joinToString("\n") { "${it.name} · ${it.location}" }
        "measurement" -> card.measurementEntry?.let { "${it.metric} · ${it.quantity}" } ?: card.text
        "ledger" -> card.ledgerEntry?.let { (listOf(it.amountLabel) + it.people + it.items).joinToString(" · ") } ?: card.text
        "todo" -> listOfNotNull(card.reminderTitle, card.reminderAt?.let {
            Instant.ofEpochMilli(it).atZone(ZoneId.of(card.zoneId)).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        }).joinToString(" · ")
        else -> card.text
    }
}
