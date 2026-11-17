package com.locusable.admh.speech

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LiveVoiceInputTest {
    @Test fun emitsPausedSpeechBeforeRecordingEnds() {
        val chunks = mutableListOf<DictationAudio>()
        DictationSegments { SpeechSegmenter({ if (it.any { sample -> sample > 0 }) 1f else 0f }) }.use {
            it.accept(FloatArray(16000) { 1f }, chunks::add)
            assertTrue(chunks.isEmpty())
            it.accept(FloatArray(24000), chunks::add)
            assertEquals(1, chunks.size)
            assertFalse(chunks.single().continues)
            it.accept(FloatArray(16000) { 1f }, chunks::add)
            it.finish(chunks::add)
            assertEquals(2, chunks.count { chunk -> chunk.samples.isNotEmpty() })
        }
    }
    @Test fun continuousSpeechProducesBoundedChunks() {
        val chunks = mutableListOf<DictationAudio>()
        DictationSegments { SpeechSegmenter({ 1f }) }.use {
            it.accept(FloatArray(9 * 16000), chunks::add)
            assertEquals(1, chunks.size)
            assertTrue(chunks.first().continues)
            assertEquals(8 * 16000, chunks.first().samples.size)
            it.finish(chunks::add)
            assertEquals(9 * 16000, chunks.sumOf { chunk -> chunk.samples.size })
        }
    }
    @Test fun carriesUnfinishedSentenceAndAudioWithoutRepeatingCommittedText() = runBlocking {
        val texts = mutableListOf<String>()
        var calls = 0
        val decoder = DictationTranscriber({ audio ->
            calls++
            if (calls == 1) TimedTranscript("第一句。第二句", emptyList(), true, listOf(
                TimedText("第一句。", 0, 16000), TimedText("第二", 16000, 80000), TimedText("句", 100000, 128000)))
            else {
                assertEquals(44000, audio.size)
                TimedTranscript("句说完了。", listOf(TimedText("句说完了。", 0, audio.size)), false)
            }
        }, texts::add)
        decoder.accept(DictationAudio(FloatArray(128000), true))
        assertEquals(listOf("第一句。"), texts)
        decoder.accept(DictationAudio(FloatArray(16000), false))
        decoder.accept(DictationAudio(FloatArray(0), false))
        assertEquals(listOf("第一句。", "第二句说完了。"), texts)
        assertEquals(2, calls)
    }
}
