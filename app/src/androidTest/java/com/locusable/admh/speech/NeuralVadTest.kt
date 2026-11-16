package com.locusable.admh.speech

import androidx.test.platform.app.InstrumentationRegistry
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

internal fun speechFixture(): FloatArray {
    val wav = InstrumentationRegistry.getInstrumentation().context.assets.open("asr_example_zh.wav").use { it.readBytes() }
    val buffer = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
    var offset = 12
    while (offset + 8 <= wav.size) {
        val length = buffer.getInt(offset + 4)
        if (String(wav, offset, 4, Charsets.US_ASCII) == "data")
            return FloatArray(length / 2) { buffer.getShort(offset + 8 + it * 2) / 32768f }
        offset += 8 + length + length % 2
    }
    error("Missing PCM fixture")
}

class NeuralVadTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun silenceAndLoudNoiseAreNotSpeech() {
        val random = java.util.Random(42)
        for (samples in listOf(FloatArray(80000), FloatArray(80000) { (random.nextFloat() - 0.5f) * 0.2f })) {
            SpeechSegmenter.create(context).use {
                it.accept(samples, samples.size)
                assertTrue(it.shouldFinishRecording)
                assertNull(it.finish(samples.size))
            }
        }
    }

    @Test fun realChineseSpeechAndQuietSpeechEndAfterTrailingSilence() {
        val source = speechFixture()
        for (gain in listOf(1f, 0.1f)) {
            val samples = FloatArray(3200) + source.map { it * gain }.toFloatArray() + FloatArray(24000)
            SpeechSegmenter.create(context).use {
                for (end in 1600..samples.size step 1600) it.accept(samples, end)
                it.accept(samples, samples.size)
                assertTrue(it.shouldFinishRecording)
                val segment = it.finish(samples.size)
                assertNotNull(segment)
                assertTrue(segment!!.end > 3200)
                assertTrue(segment.end < samples.size)
                assertNull(it.finish(samples.size))
            }
        }
    }
}
