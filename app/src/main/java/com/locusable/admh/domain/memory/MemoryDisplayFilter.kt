package com.locusable.admh.domain.memory

internal fun isSingleCharacterMemory(text: String): Boolean {
    if (isSingleSpacedLanguageWord(text)) return true
    val characters = mutableListOf<Int>()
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
            characters.add(codePoint)
        }
    }
    if (characters.distinct().size <= 1) return true
    if (characters.size > 2) return false
    val scripts = characters.map { Character.UnicodeScript.of(it) }
    return (scripts.any { it == Character.UnicodeScript.HIRAGANA || it == Character.UnicodeScript.KATAKANA } &&
        characters.all { Character.UnicodeScript.of(it) in setOf(Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HAN) || it == 0x30FC || it == 0xFF70 }) ||
        scripts.all { it == Character.UnicodeScript.HANGUL }
}

private val singleWord = Regex("[\\p{P}\\p{Z}\\s]*(\\p{L}[\\p{L}\\p{M}]*(?:['’]\\p{L}[\\p{L}\\p{M}]*)*)[\\p{P}\\p{Z}\\s]*")

private val spacedWordScripts = setOf(
    Character.UnicodeScript.LATIN,
    Character.UnicodeScript.CYRILLIC,
    Character.UnicodeScript.GREEK,
    Character.UnicodeScript.ARABIC,
    Character.UnicodeScript.HEBREW,
    Character.UnicodeScript.ARMENIAN,
    Character.UnicodeScript.GEORGIAN,
    Character.UnicodeScript.DEVANAGARI,
    Character.UnicodeScript.BENGALI,
    Character.UnicodeScript.GURMUKHI,
    Character.UnicodeScript.GUJARATI,
    Character.UnicodeScript.ORIYA,
    Character.UnicodeScript.TAMIL,
    Character.UnicodeScript.TELUGU,
    Character.UnicodeScript.KANNADA,
    Character.UnicodeScript.MALAYALAM,
    Character.UnicodeScript.SINHALA,
    Character.UnicodeScript.ETHIOPIC
)

private fun isSingleSpacedLanguageWord(text: String): Boolean {
    val word = singleWord.matchEntire(text)?.groupValues?.get(1) ?: return false
    val scripts = word.codePoints().toArray()
        .filter { Character.isLetter(it) }
        .map { Character.UnicodeScript.of(it) }
        .toSet()
    return scripts.size == 1 && scripts.first() in spacedWordScripts
}
