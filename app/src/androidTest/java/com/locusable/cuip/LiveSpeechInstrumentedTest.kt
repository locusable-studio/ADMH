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
    fun wholeUtterancePreservesBothSentences() {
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
                val all = pcm + FloatArray(16_000) + pcm
                val detector = com.locusable.cuip.speech.SpeechSegmenter()
                detector.accept(all, all.size)
                val speech = detector.finish(all.size)!!
                val final = com.locusable.cuip.speech.SenseVoiceEngine.transcribe(store, all.copyOfRange(speech.start, speech.end))
                assertTrue(final.contains("欢迎大家"))
                assertEquals(2, Regex("语音识别模型").findAll(final).count())
                Log.i("CuipSpeechTest", "Whole utterance recognized with both sentences")
            }
        }
    }
}
