package com.locusable.admh.capture

import com.locusable.admh.speech.*
import org.junit.Assert.*
import org.junit.Test

class VocabularyCorrectionTest {
    private fun sound(c: Char): String = when (c) {
        '张', '章' -> "zhang"
        '伟', '玮', '韦' -> "wei"
        else -> c.lowercaseChar().toString()
    }
    private fun corrector(vararg words: String) = VocabularyCorrection(words.toList(), ::sound)

    @Test fun correctsNamesWithoutChangingPunctuationOrUnrelatedText() {
        assertEquals("请找张伟，张伟明天回复。", corrector("张伟").correct("请找章玮，张伟明天回复。"))
        assertEquals("张，伟", corrector("张伟").correct("张，伟"))
    }
    @Test fun ambiguousHomophonesDoNotChooseAnIdentity() {
        assertEquals("章韦和章玮", corrector("张伟", "章玮").correct("章韦和章玮"))
    }
    @Test fun englishCapitalizationRespectsWordBoundaries() {
        assertEquals("OpenAI openaix xopenai", corrector("OpenAI").correct("openai openaix xopenai"))
    }
    @Test fun longestPhraseWinsAndRemovingWordsStopsCorrection() {
        assertEquals("章玮公司", corrector("张伟", "章玮公司").correct("张伟公司"))
        assertEquals("章玮", corrector().correct("章玮"))
    }
    @Test fun correctedWordsAndSentencesPreserveAudioTiming() {
        val words = listOf(TimedText("章", 0, 100), TimedText("玮。", 100, 300))
        val result = corrector("张伟").correct(TimedTranscript("章玮。", timedSentences(words), true, words))
        assertEquals("张伟。", result.text)
        assertEquals(listOf(TimedText("张",0,100), TimedText("伟。",100,300)), result.words)
        assertEquals(listOf(TimedText("张伟。",0,300)), result.parts)
        assertTrue(result.aligned)
    }
}
