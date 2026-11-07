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
class WhisperInstrumentedTest {
    @Test
    fun downloadedModelTranscribesChineseOnDevice() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val model = java.io.File(instrumentation.targetContext.noBackupFilesDir, "speech/ggml-base.bin")
        org.junit.Assume.assumeTrue("Whisper 对比需要旧模型", model.length() == 147_951_465L)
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
        val start = System.nanoTime()
        val text = WhisperNative.transcribe(model.absolutePath, pcm, 4, AtomicBoolean(false)).toString(Charsets.UTF_8)
        Log.i("CuipSpeechTest", "durationMs=${(System.nanoTime() - start) / 1_000_000}; text=$text")
        assertTrue("未正确识别中文样本：$text", text.contains("语音识别"))
    }
}
