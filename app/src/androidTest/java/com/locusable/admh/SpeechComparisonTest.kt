package com.locusable.admh

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speech.SenseVoiceEngine
import com.locusable.admh.speech.SpeechModelStore
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SpeechComparisonTest {
    @Test
    fun compareChineseEngines() {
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
        val store = SpeechModelStore.get(instrumentation.targetContext)
        if (store.state.value != ModelState.Ready) {
            store.download()
            val result = runBlocking { withTimeout(300_000) {
                store.state.first { it == ModelState.Ready || it is ModelState.Failed }
            } }
            assertEquals(ModelState.Ready, result)
        }
        val directory = store.model.parentFile!!
        runBlocking {
            val begin = System.nanoTime()
            SenseVoiceEngine.prepare(store)
            Log.i("CuipSpeechTest", "Production preloadMs=${(System.nanoTime()-begin)/1000000}")
            repeat(2) {
                val start = System.nanoTime()
                val text = SenseVoiceEngine.transcribe(store, pcm)
                Log.i("CuipSpeechTest", "Production warmMs=${(System.nanoTime()-start)/1000000} text=$text")
                assertEquals("欢迎大家来体验达摩院推出的语音识别模型", text.filter { it in '\u4e00'..'\u9fff' })
            }
        }
    }
}
