package com.locusable.admh.ui.cards

import com.locusable.admh.domain.card.CardRecord

private fun comparableCardText(text: String): String = text.trim().replace(Regex("\\s+"), " ")

internal fun cardStructuredText(record: CardRecord): List<String> = when (record.category) {
    "todo" -> listOf(record.todoTitle)
    "measurement" -> record.measurementEntry?.let { listOf(it.metric, it.quantity) }.orEmpty()
    "item" -> record.items.filter { record.archived || !it.archived }.flatMap { listOf(it.name, it.location) }
    "ledger" -> record.ledgerEntry?.let { listOf(it.amountLabel, it.typeLabel) + it.people + it.items }.orEmpty()
    else -> emptyList()
}

internal fun cardHeading(record: CardRecord): String {
    if (record.category == "todo") return ""
    val title = record.title.trim()
    val body = if (record.category in setOf("item", "measurement")) emptyList() else
        listOf(record.text, record.text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty())
    val displayed = cardStructuredText(record) + body
    return title.takeUnless { candidate -> displayed.any { comparableCardText(it) == comparableCardText(candidate) } }.orEmpty()
}

internal fun ledgerSupportingText(record: CardRecord): String {
    val text = record.text.trim()
    val displayed = cardStructuredText(record) + cardHeading(record)
    return text.takeUnless { candidate -> displayed.any { comparableCardText(it) == comparableCardText(candidate) } }.orEmpty()
}

internal fun cardSearchText(record: CardRecord): List<String> =
    listOf(cardHeading(record)) + cardStructuredText(record) + record.tags + when (record.category) {
        "ledger" -> listOf(ledgerSupportingText(record))
        "todo", "item", "measurement" -> emptyList()
        else -> listOf(record.displayText)
    }
