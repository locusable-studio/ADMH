package com.locusable.cuip.agent

internal enum class CardTask {
    RECORD, OPERATE, QUERY, CONTINUE, CANCEL, ACKNOWLEDGE, CLARIFY;

    fun allowedTools(): Set<String> = when (this) {
        QUERY -> setOf("search", "show_cards", "clarify")
        RECORD, OPERATE, CONTINUE -> setOf("search", "submit", "stage", "finish", "clarify")
        else -> emptySet()
    }
}
