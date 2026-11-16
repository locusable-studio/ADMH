package com.locusable.admh.domain.memory

internal fun isSingleCharacterMemory(text: String): Boolean {
    var firstCodePoint: Int? = null
    var offset = 0
    while (offset < text.length) {
        val codePoint = text.codePointAt(offset)
        offset += Character.charCount(codePoint)
        val punctuation = Character.getType(codePoint) in setOf(
            Character.CONNECTOR_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt(),
            Character.START_PUNCTUATION.toInt(), Character.END_PUNCTUATION.toInt(),
            Character.INITIAL_QUOTE_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt(),
            Character.OTHER_PUNCTUATION.toInt())
        if (!punctuation && !Character.isWhitespace(codePoint) && !Character.isSpaceChar(codePoint)) {
            if (firstCodePoint != null && codePoint != firstCodePoint) return false
            firstCodePoint = codePoint
        }
    }
    return firstCodePoint != null
}
