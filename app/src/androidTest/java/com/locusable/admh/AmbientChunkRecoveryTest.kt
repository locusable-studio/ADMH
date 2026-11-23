package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.locusable.admh.capture.AmbientChunk
import com.locusable.admh.capture.drainAmbientChunks
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.speech.SpeechSegment
import com.locusable.admh.speech.TimedText
import com.locusable.admh.speech.TimedTranscript
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AmbientChunkRecoveryTest {
    private suspend fun isolated(block: suspend (Context) -> Unit) {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = File(app.cacheDir, "ambient-recovery-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) = app.getSharedPreferences("${root.name}-$name", mode)
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(root, "private").apply { mkdirs() }
        }
        try { block(context) } finally { root.deleteRecursively() }
    }

    private fun audio(context: Context, session: String, start: Long): AmbientChunk =
        AmbientChunk.create(context, session, start).also {
            it.append(ShortArray(16000) { 4000 }, 16000)
            it.close()
        }

    private suspend fun transcribe(context: Context, id: String): Boolean = AmbientChunk.processAligned(context, id,
        recognize = { TimedTranscript("保留文字。", listOf(TimedText("保留文字。", 0, it.size)), true) },
        segment = { SpeechSegment(0, it.size) }, enqueueSpeakers = { _, _, _, _, _, _ -> })

    @Test fun invalidPcmIsPersistentlyIsolatedWithoutLosingAudioOrBlockingTheSession() = runBlocking {
        isolated { context ->
            val bad = audio(context, "same", 1000)
            bad.pcm.writeBytes(byteArrayOf(1, 2, 3))
            val good = audio(context, "same", 2000)
            val folder = AppStorage.directory(context, "recordings/ambient")
            assertTrue(drainAmbientChunks(AmbientChunk.pending(context), process = { transcribe(context, it) }))
            assertTrue(File(folder, "${bad.id}.failed").exists())
            assertTrue(File(folder, "${bad.id}.json").exists())
            assertArrayEquals(byteArrayOf(1, 2, 3), bad.pcm.readBytes())
            assertTrue(AmbientChunk.pending(context).isEmpty())
            assertEquals(0L, AmbientChunk.pendingBytes(context))
            assertFalse(good.pcm.exists())
            assertEquals("保留文字。", MemoryStore.list(context).single().text)
            assertTrue(AmbientChunk.processAligned(context, bad.id, recognize = { error("isolated") }))
            AmbientChunk.finishInterruptedSessions(context)
            assertTrue("Restart must not requeue failed-only sessions", AmbientChunk.pending(context).isEmpty())
            assertEquals(3000L, AmbientChunk.transcriptionCutoff(context, 3000L))
        }
    }

    @Test fun invalidMetadataAndPreparedStateRetainOriginalFiles() = runBlocking {
        isolated { context ->
            val malformed = audio(context, "first", 1000)
            val prepared = audio(context, "second", 2000)
            val folder = AppStorage.directory(context, "recordings/ambient")
            File(folder, "${malformed.id}.json").writeText("{not-json")
            val preparedFile = File(folder, "${prepared.id}.json")
            preparedFile.writeText(JSONObject(preparedFile.readText()).put("aligned_prepared", JSONObject()).toString())
            assertTrue(drainAmbientChunks(AmbientChunk.pending(context), process = { transcribe(context, it) }))
            for (chunk in listOf(malformed, prepared)) {
                assertTrue(chunk.pcm.exists())
                assertTrue(File(folder, "${chunk.id}.json").exists())
                assertTrue(File(folder, "${chunk.id}.failed").exists())
            }
            assertEquals(0L, AmbientChunk.pendingBytes(context))
            assertTrue(MemoryStore.list(context).isEmpty())
        }
    }

    @Test fun inferenceFailureIsNotCorruptionAndOnlyBlocksLaterChunksInThatSession() = runBlocking {
        isolated { context ->
            val first = audio(context, "same", 1000)
            val second = audio(context, "same", 2000)
            val independent = audio(context, "other", 3000)
            val folder = AppStorage.directory(context, "recordings/ambient")
            assertFalse(drainAmbientChunks(AmbientChunk.pending(context), process = { id ->
                if (id == first.id) AmbientChunk.processAligned(context, id,
                    recognize = { throw IllegalArgumentException("shared model failure, not malformed data") },
                    segment = { SpeechSegment(0, it.size) })
                else transcribe(context, id)
            }))
            assertEquals(listOf(first.id, second.id), AmbientChunk.pending(context))
            assertTrue(first.pcm.exists())
            assertTrue(second.pcm.exists())
            assertFalse(independent.pcm.exists())
            assertFalse(folder.listFiles().orEmpty().any { it.extension == "failed" })
            assertTrue(AmbientChunk.pendingBytes(context) > 0)
            assertTrue(drainAmbientChunks(AmbientChunk.pending(context), process = { transcribe(context, it) }))
        }
    }

    @Test fun checkpointIoFailureIsRetryableAndDoesNotIsolatePreparedAudio() = runBlocking {
        isolated { context ->
            val chunk = audio(context, "same", 1000)
            val folder = AppStorage.directory(context, "recordings/ambient")
            try {
                AmbientChunk.processAligned(context, chunk.id,
                    recognize = { TimedTranscript("已保存。", listOf(TimedText("已保存。", 0, it.size)), true) },
                    segment = { SpeechSegment(0, it.size) },
                    enqueueSpeakers = { _, _, _, _, _, _ -> throw IOException("temporary storage failure") })
                fail("Expected IO failure")
            } catch (_: IOException) { }
            assertTrue(chunk.pcm.exists())
            assertFalse(File(folder, "${chunk.id}.failed").exists())
            assertTrue(AmbientChunk.processAligned(context, chunk.id,
                recognize = { error("Must reuse checkpoint") }, enqueueSpeakers = { _, _, _, _, _, _ -> }))
        }
    }

    @Test fun corruptTailIsArchivedWithoutQuarantiningTheNextNormalChunk() = runBlocking {
        isolated { context ->
            val folder = AppStorage.directory(context, "recordings/ambient")
            val tail = File(folder, "aligned-${UUID.nameUUIDFromBytes("same".toByteArray())}.state")
            val damaged = "{invalid-tail"
            tail.writeText(damaged)
            val chunk = audio(context, "same", 1000)
            assertTrue(transcribe(context, chunk.id))
            assertEquals(damaged, File(folder, "${chunk.id}.failed-tail").readText())
            assertFalse(File(folder, "${chunk.id}.failed").exists())
            assertTrue(AmbientChunk.pending(context).isEmpty())
            assertEquals(0L, AmbientChunk.pendingBytes(context))
            assertEquals("保留文字。", MemoryStore.list(context).single().text)
        }
    }

    @Test fun quarantinedGapDoesNotJoinAudioAcrossTheMissingChunkAndPreservesTheTail() = runBlocking {
        isolated { context ->
            val first = AmbientChunk.create(context, "same", 1000)
            first.append(ShortArray(16000) { 4000 }, 16000)
            first.markContinuation()
            first.close()
            assertTrue(AmbientChunk.processAligned(context, first.id,
                recognize = { TimedTranscript("未完句", listOf(TimedText("未完句", 0, it.size)), true) },
                segment = { SpeechSegment(0, it.size) }, enqueueSpeakers = { _, _, _, _, _, _ -> }))
            val bad = audio(context, "same", 2000)
            bad.pcm.writeBytes(byteArrayOf(1))
            val next = audio(context, "same", 3000)
            assertTrue(transcribe(context, bad.id))
            assertTrue(AmbientChunk.processAligned(context, next.id,
                recognize = {
                    assertEquals("Must not concatenate pre-gap audio", 16000, it.size)
                    TimedTranscript("断点后。", listOf(TimedText("断点后。", 0, it.size)), true)
                }, segment = { SpeechSegment(0, it.size) }, enqueueSpeakers = { _, _, _, _, _, _ -> }))
            val folder = AppStorage.directory(context, "recordings/ambient")
            val archive = JSONObject(File(folder, "${next.id}.failed-tail").readText())
            assertTrue(archive.getString("pcm").isNotEmpty())
            assertEquals("断点后。", MemoryStore.list(context).single().text)
            assertTrue(bad.pcm.exists())
            assertEquals(0L, AmbientChunk.pendingBytes(context))
        }
    }
}
