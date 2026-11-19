package com.locusable.admh.data.settings

import android.content.Context
import android.icu.text.Transliterator
import com.locusable.admh.speech.TimedTranscript
import com.locusable.admh.speech.VocabularyCorrection

internal object CustomVocabulary {
    private fun preferences(context: Context) = com.locusable.admh.data.settings.StoragePreferences.get(context, "custom-vocabulary")
    fun load(context: Context): String = preferences(context).getString("words", "").orEmpty()
    fun words(text: String): List<String> = text.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()
    fun valid(text: String): Boolean = text.length <= 20_000 && words(text).let { list ->
        list.size <= 500 && list.all { it.length in 2..64 && it.any(Char::isLetter) && it.none(Char::isISOControl) }
    }
    @Synchronized
    fun save(context: Context, text: String): Boolean {
        require(valid(text))
        return preferences(context).edit().putString("words", words(text).joinToString("\n")).commit()
    }
    private var cachedText: String? = null
    private var correction: VocabularyCorrection? = null
    private val transliterator by lazy { Transliterator.getInstance("Han-Latin; Latin-ASCII; Lower") }
    private val sounds = object : LinkedHashMap<Char, String>(1024, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Char, String>?): Boolean = size > 4096
    }
    @Synchronized
    fun correct(context: Context, transcript: TimedTranscript): TimedTranscript {
        val text = load(context)
        if (text.isBlank()) return transcript
        if (cachedText != text) {
            correction = VocabularyCorrection(words(text)) { char ->
                sounds.getOrPut(char) {
                    if (Character.UnicodeScript.of(char.code) == Character.UnicodeScript.HAN)
                        "han:" + transliterator.transliterate(char.toString()).trim()
                    else "text:" + char.lowercaseChar()
                }
            }
            cachedText = text
        }
        return checkNotNull(correction).correct(transcript)
    }
}
