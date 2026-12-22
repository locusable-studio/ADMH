package com.locusable.admh

import com.locusable.admh.speech.TimedText
import com.locusable.admh.speech.TimedTranscript
import com.locusable.admh.speech.VocabularyCorrection
import org.junit.Assert.*
import org.junit.Test

class VocabularyCorrectionTest {
    private fun vocabulary(vararg names: String) = VocabularyCorrection(names.toList()) { char ->
        when (char) {
            '澈', '彻', '撤' -> "che"
            '诗', '师', '狮' -> "shi"
            '林', '琳' -> "lin"
            else -> char.lowercase()
        }
    }

    @Test fun longestMatchPreservesAmbiguousWordsAndSingleCharacters() {
        val words = vocabulary("林", "林澈", "琳彻老师", "林撤老狮")
        assertEquals("琳和林澈", words.correct("琳和林彻"))
        assertEquals("林彻老诗", words.correct("林彻老诗"))
        assertEquals("琳彻老师", words.correct("琳彻老师"))
        assertEquals("林澈老师", vocabulary("林澈", "林澈老师").correct("林彻老诗"))
    }

    @Test fun latinNamesRespectWordBoundariesAndUseEntityCapitalization() {
        val words = vocabulary("ADMH","Android Studio")
        assertEquals("ADMH 和 Android Studio",words.correct("admh 和 android studio"))
        val text = "admh2 myadmh test_admh admh_tools"
        assertEquals(text,words.correct(text))
    }

    @Test fun spacesAndTokenTimingsSurviveCorrections() {
        val words = listOf(TimedText("林 ",0,10), TimedText("彻",10,20), TimedText("说",21,35))
        val input = TimedTranscript("林 彻说",listOf(TimedText("林 彻说",0,35)),true,words)
        val result = vocabulary("林澈").correct(input)
        assertEquals("林 澈说",result.text)
        assertEquals(listOf(words[0],words[1].copy(text="澈"),words[2]),result.words)
        assertEquals(0,result.parts.first().start)
        assertEquals(35,result.parts.last().end)
        assertSame(result,vocabulary("林澈").correct(result))
        assertSame(input,vocabulary().correct(input))
    }
}
