package com.locusable.cuip

import android.util.Log
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import com.locusable.cuip.speech.ModelState
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.speech.ModelStore
import com.locusable.cuip.speech.WhisperNative
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class LiveSpeechInstrumentedTest {
    @Test
    fun sentencesAppearBeforeFinalCorrection() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val wav = instrumentation.context.assets.open("asr_example_zh.wav").use { it.readBytes() }
        val buffer = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var pcm = FloatArray(0)
        while (offset + 8 <= wav.size) {
            val tag = String(wav, offset, 4, Charsets.US_ASCII)
            val length = buffer.getInt(offset + 4)
            if (tag == "fmt ") {
                assertEquals(1, buffer.getShort(offset + 8).toInt())
                assertEquals(1, buffer.getShort(offset + 10).toInt())
                assertEquals(16_000, buffer.getInt(offset + 12))
                assertEquals(16, buffer.getShort(offset + 22).toInt())
            }
            if (tag == "data") {
                pcm = FloatArray(length / 2) { buffer.getShort(offset + 8 + it * 2) / 32768f }
                break
            }
            offset += 8 + length + length % 2
        }
        assertTrue(pcm.isNotEmpty())
        val store = ModelStore.get(instrumentation.targetContext)
        if (store.state.value != ModelState.Ready) {
            store.download()
            val result = runBlocking { withTimeout(300_000) {
                store.state.first { it == ModelState.Ready || it is ModelState.Failed }
            } }
            assertEquals(ModelState.Ready, result)
        }
        runBlocking {
            withTimeout(60_000) {
                com.locusable.cuip.speech.SenseVoiceEngine.prepare(store)
                val previews = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
                val live = com.locusable.cuip.speech.LiveTranscription(
                    recognize = { com.locusable.cuip.speech.SenseVoiceEngine.transcribe(store, it) },
                    onDraft = { previews.trySend(it) }
                )
                val sentence = pcm + FloatArray(16_000)
                val all = sentence + sentence
                val segmenter = com.locusable.cuip.speech.SpeechSegmenter()
                val final = live.record { emit ->
                    segmenter.accept(all, sentence.size).forEach {
                        Log.i("CuipSpeechTest", "Segment samples=${it.start}..${it.end}")
                        emit(all.copyOfRange(it.start, it.end))
                    }
                    val first = previews.receive()
                    assertTrue("First draft: $first", first.contains("欢迎大家") && first.contains("语音识别模型"))
                    Log.i("CuipSpeechTest", "Live first sentence received before end")
                    segmenter.accept(all, all.size).forEach { emit(all.copyOfRange(it.start, it.end)) }
                    val second = previews.receive()
                    assertTrue(second.length > first.length)
                    assertTrue(second.contains("\n"))
                    Log.i("CuipSpeechTest", "Live second sentence received before end")
                    all
                }
                assertTrue(final.contains("欢迎大家"))
                assertEquals(2, Regex("语音识别模型").findAll(final).count())
                Log.i("CuipSpeechTest", "Live sentences saved without correction")
            }
        }
    }
}
