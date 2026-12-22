package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.icu.text.Transliterator
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.speech.TimedTranscript
import com.locusable.admh.speech.VocabularyCorrection

internal object EntityVocabulary {
    private data class Cache(val db: SQLiteDatabase, val revision: Long, val names: List<String>,
        val correction: VocabularyCorrection)
    @Volatile private var cache: Cache? = null
    // Lookup can suggest near matches. Replacing transcript text requires matching tones.
    private val lookup = Sounds("Han-Latin; Latin-ASCII; Lower")
    private val transcription = Sounds("Han-Latin; Lower")

    private class Sounds(transform: String) {
        private val transliterator by lazy { Transliterator.getInstance(transform) }
        private val sounds = object : LinkedHashMap<Char, String>(1024, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Char, String>?): Boolean = size > 4096
        }

        @Synchronized
        fun sound(char: Char) = sounds.getOrPut(char) {
            if (Character.UnicodeScript.of(char.code) == Character.UnicodeScript.HAN)
                "han:" + transliterator.transliterate(char.toString()).trim()
            else "text:" + char.lowercaseChar()
        }
    }

    fun pronunciation(name: String) = name.toList().joinToString("/", transform = lookup::sound)

    suspend fun correct(context: Context, transcript: TimedTranscript): TimedTranscript {
        if (transcript.text.isBlank()) return transcript
        val correction = SessionStore.read(context) { db ->
            val revision = JournalStore.changes.value
            val previous = cache?.takeIf { it.db === db }
            if (previous?.revision == revision) return@read previous.correction
            val names = db.rawQuery("SELECT name FROM page ORDER BY name", null).use { rows ->
                buildList { while (rows.moveToNext()) add(rows.getString(0)) }
            }
            val index = if (previous?.names == names) previous.correction else VocabularyCorrection(names, transcription::sound)
            cache = Cache(db, revision, names, index)
            index
        }
        return correction.correct(transcript)
    }
}
