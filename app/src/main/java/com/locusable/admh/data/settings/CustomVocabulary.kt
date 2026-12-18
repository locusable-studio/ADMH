package com.locusable.admh.data.settings

import android.content.Context
import android.icu.text.Transliterator
import com.locusable.admh.speech.TimedTranscript
import com.locusable.admh.speech.VocabularyCorrection

internal object CustomVocabulary {
    private fun preferences(context: Context) = com.locusable.admh.data.settings.StoragePreferences.get(context, "custom-vocabulary")
    const val MAX_TERMS = 500
    fun load(context: Context): List<String> {
        val prefs = preferences(context)
        return prefs.getStringSet("terms", null)?.toList()
            ?: prefs.getString("words", "").orEmpty().lineSequence()
                .map(String::trim).filter(String::isNotEmpty).distinct().toList()
    }

    fun validTerm(term: String) = term.length in 2..64 && term.any(Char::isLetter) &&
        term.none(Char::isISOControl) && term == term.trim()

    fun fits(words: Set<String>) = words.size <= MAX_TERMS &&
        words.sumOf { it.length } + (words.size - 1).coerceAtLeast(0) <= 20_000

    @Synchronized
    fun save(context: Context, words: Set<String>): Boolean {
        require(fits(words) && words.all(::validTerm))
        return preferences(context).edit().putStringSet("terms", words).remove("words").commit()
    }

    private var cachedWords: List<String>? = null
    private var correction: VocabularyCorrection? = null
    private val transliterator by lazy { Transliterator.getInstance("Han-Latin; Latin-ASCII; Lower") }
    private val sounds = object : LinkedHashMap<Char, String>(1024, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Char, String>?): Boolean = size > 4096
    }

    private fun sound(char: Char) = sounds.getOrPut(char) {
        if (Character.UnicodeScript.of(char.code) == Character.UnicodeScript.HAN)
            "han:" + transliterator.transliterate(char.toString()).trim()
        else "text:" + char.lowercaseChar()
    }

    @Synchronized
    fun pronunciation(name: String) = name.toList().joinToString("/",transform=::sound)

    @Synchronized
    fun correct(context: Context, transcript: TimedTranscript): TimedTranscript {
        val words = load(context)
        if (words.isEmpty()) return transcript
        if (cachedWords != words) {
            correction = VocabularyCorrection(words,::sound)
            cachedWords = words
        }
        return checkNotNull(correction).correct(transcript)
    }
}
