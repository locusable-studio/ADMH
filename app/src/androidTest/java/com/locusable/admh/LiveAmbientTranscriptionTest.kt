package com.locusable.admh

import com.locusable.admh.data.memory.MemoryStore

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.capture.*
import com.locusable.admh.speech.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class LiveAmbientTranscriptionTest {
    @Test fun eachCompletedAudioChunkIsImmediatelyReadableWithoutSummary() = runBlocking {
        withTimeout(60_000) {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val app = instrumentation.targetContext
            val model = SpeechModelStore.get(app)
            assertEquals(ModelState.Ready, model.state.value)
            val root = File(app.cacheDir, "live-ambient-${UUID.randomUUID()}").apply { mkdirs() }
            val context = object : ContextWrapper(app) {
                override fun getFilesDir() = File(root, "files").apply { mkdirs() }
                override fun getNoBackupFilesDir() = File(root, "private").apply { mkdirs() }
            }
            try {
                val wav = instrumentation.context.assets.open("asr_example_zh.wav").use { it.readBytes() }
                val buffer = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
                var offset = 12
                var pcm = ShortArray(0)
                while (offset + 8 <= wav.size) {
                    val length = buffer.getInt(offset + 4)
                    if (String(wav, offset, 4, Charsets.US_ASCII) == "data") {
                        pcm = ShortArray(length / 2) { buffer.getShort(offset + 8 + it * 2) }
                        break
                    }
                    offset += 8 + length + length % 2
                }
                assertTrue(pcm.isNotEmpty())
                var previousCount = 0
                repeat(2) { index ->
                    val revision = MemoryStore.changes.value
                    val chunk = AmbientChunk.create(context, "test-session", 1000L + index * 10_000)
                    chunk.append(pcm, pcm.size)
                    assertFalse(AmbientChunk.pending(context).contains(chunk.id))
                    chunk.close()
                    assertTrue(AmbientChunk.pending(context).contains(chunk.id))
                    assertTrue(AmbientChunk.processAligned(context, chunk.id, { SenseVoiceEngine.transcribeTimed(model, it) }))
                    val rows = MemoryStore.list(context)
                    assertTrue(rows.size > previousCount)
                    assertTrue(rows.any { it.id == chunk.id && it.text.contains("欢迎大家") })
                    assertTrue(MemoryStore.changes.value > revision)
                    assertFalse(chunk.pcm.exists())
                    previousCount = rows.size
                }
                assertTrue(AmbientChunk.pending(context).isEmpty())
            } finally {
                root.deleteRecursively()
            }
        }
    }
}
