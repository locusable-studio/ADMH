package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.capture.AmbientCaptureWindow
import com.locusable.admh.capture.AmbientChunk
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.speech.SpeechSegment
import com.locusable.admh.speech.SpeechSegmenter
import com.locusable.admh.speech.TimedText
import com.locusable.admh.speech.TimedTranscript
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AmbientCapturePowerTest {
    private lateinit var root: File
    private lateinit var context: Context

    @Before fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        root = Files.createTempDirectory(app.cacheDir.toPath(), "ambient-power-").toFile()
        context = object : ContextWrapper(app) { override fun getFilesDir() = root }
    }

    @After fun tearDown() {
        RecordStorage.database(context).close()
        root.deleteRecursively()
    }

    @Test fun silentWindowsReuseNativeVadWithoutWritingOrQueuingChunks() {
        val capture = Capture(SpeechSegmenter.create(context))
        var boundaries = 0
        capture.window.use {
            repeat(500) {
                capture.feed(SILENCE)
                if (capture.window.shouldFinish) {
                    capture.finish()
                    boundaries++
                }
            }
            capture.finish(keepQuietPreRoll = false)
        }
        assertTrue(boundaries >= 3)
        assertTrue(capture.created.isEmpty())
        assertTrue(capture.enqueued.isEmpty())
        assertTrue(AmbientChunk.pending(context).isEmpty())
    }

    @Test fun speechAfterAQuietRolloverKeepsPreRollAndReusesBounds() = runBlocking {
        val capture = Capture()
        var speechStarts: Long
        capture.window.use {
            while (!capture.window.shouldFinish) capture.feed(QUIET)
            capture.finish()
            assertTrue(capture.created.isEmpty())
            speechStarts = capture.now
            repeat(8) { capture.feed(VOICE) }
            while (!capture.window.shouldFinish) capture.feed(QUIET)
            capture.finish()
        }
        val id = capture.enqueued.single()
        assertEquals(id, capture.created.single().id)
        assertEquals(speechStarts - 200, id.substringBefore('-').toLong())
        assertTrue(AmbientChunk.processAligned(context, id,
            segment = { error("A normal sealed chunk should not run a second VAD pass") },
            recognize = { audio ->
                assertEquals(3200 + 8 * FRAME + 3200, audio.size)
                assertEquals(QUIET[0] / 32768f, audio[3199], 0f)
                assertEquals(VOICE[0] / 32768f, audio[3200], 0f)
                assertEquals(VOICE[0] / 32768f, audio[3200 + 8 * FRAME - 1], 0f)
                assertEquals(QUIET[0] / 32768f, audio[3200 + 8 * FRAME], 0f)
                transcript("保留句首句尾", 3200, 3200 + 8 * FRAME)
            },
            enqueueSpeakers = { _, _, _, _, _, _ -> },
        ))
        val saved = checkNotNull(SessionStore.locked(context) { MemoryStore.read(it, id) })
        assertEquals(speechStarts, saved.startedAt)
        assertEquals(speechStarts + 8 * FRAME / 16, saved.endedAt)
        assertEquals("保留句首句尾", saved.text)
    }

    @Test fun endOfStreamFlushesShortAlignedTailAfterAHardSplit() = runBlocking {
        val capture = Capture()
        capture.window.use {
            repeat(16) { capture.feed(VOICE) }
            capture.finish(split = true)
            assertTrue(capture.window.awaitingContinuation)
            capture.finish(keepQuietPreRoll = false)
            assertFalse(capture.window.awaitingContinuation)
        }
        val (voiced, end) = capture.enqueued
        assertFalse(capture.created.last().pcm.exists())
        for (id in listOf(voiced, end)) {
            assertTrue(AmbientChunk.processAligned(context, id,
                segment = { error("The short retained tail already has known speech bounds") },
                recognize = { audio ->
                    if (id == end) assertEquals(1664, audio.size)
                    transcript("结尾", audio.size - 64, audio.size)
                },
                enqueueSpeakers = { _, _, _, _, _, _ -> },
            ))
        }
        assertNull(SessionStore.locked(context) { MemoryStore.read(it, voiced) })
        assertEquals("结尾", SessionStore.locked(context) { MemoryStore.read(it, end) }?.text)
    }

    @Test fun realContinuationPreservesFollowingSamplesAndRescansTheJoin() = runBlocking {
        val capture = Capture()
        capture.window.use {
            repeat(16) { capture.feed(VOICE) }
            capture.finish(split = true)
            capture.feed(QUIET)
            repeat(6) { capture.feed(VOICE) }
            capture.finish(keepQuietPreRoll = false)
        }
        val (first, next) = capture.enqueued
        assertEquals(7L * FRAME * 2, capture.created.last().pcm.length())
        assertTrue(AmbientChunk.processAligned(context, first,
            segment = { error("First chunk has cached bounds") },
            recognize = { audio -> transcript("前一句", audio.size - 64, audio.size) },
            enqueueSpeakers = { _, _, _, _, _, _ -> },
        ))
        var scans = 0
        assertTrue(AmbientChunk.processAligned(context, next,
            segment = { audio ->
                scans++
                assertEquals(1664 + 7 * FRAME, audio.size)
                assertEquals(QUIET[0] / 32768f, audio[1664], 0f)
                SpeechSegment(0, audio.size)
            },
            recognize = { audio -> transcript("续接", audio.size - FRAME, audio.size) },
            enqueueSpeakers = { _, _, _, _, _, _ -> },
        ))
        assertEquals(1, scans)
        assertEquals("续接", SessionStore.locked(context) { MemoryStore.read(it, next) }?.text)
    }

    @Test fun quietSuccessorDoesNotLoseKnownTailWhenJoinVadFindsNoSpeech() = runBlocking {
        val capture = Capture()
        capture.window.use {
            repeat(16) { capture.feed(VOICE) }
            capture.finish(split = true)
            while (!capture.window.shouldFinish) capture.feed(QUIET)
            capture.finish()
        }
        val (first, next) = capture.enqueued
        assertTrue(AmbientChunk.processAligned(context, first,
            segment = { error("First chunk has cached bounds") },
            recognize = { audio -> transcript("结尾", audio.size - 64, audio.size) },
            enqueueSpeakers = { _, _, _, _, _, _ -> },
        ))
        assertTrue(AmbientChunk.processAligned(context, next,
            segment = { audio ->
                assertTrue(audio.size > 1664)
                null // The retained voice is shorter than the minimum speech duration.
            },
            recognize = { audio ->
                assertEquals(1664, audio.size)
                transcript("结尾", audio.size - 64, audio.size)
            },
            enqueueSpeakers = { _, _, _, _, _, _ -> },
        ))
        assertNull(SessionStore.locked(context) { MemoryStore.read(it, first) })
        assertEquals("结尾", SessionStore.locked(context) { MemoryStore.read(it, next) }?.text)
    }

    @Test fun interruptedSpeechRemainsDurableAndUsesFallbackVad() = runBlocking {
        val capture = Capture()
        capture.window.use {
            repeat(6) { capture.feed(VOICE) }
            assertTrue(AmbientChunk.pending(context).isEmpty()) // Not readable by the worker while active.
        }
        val id = capture.created.single().id
        assertTrue(capture.enqueued.isEmpty())
        assertEquals(listOf(id), AmbientChunk.pending(context))
        var scans = 0
        assertTrue(AmbientChunk.processAligned(context, id,
            segment = { audio ->
                scans++
                assertEquals(6 * FRAME, audio.size)
                SpeechSegment(0, audio.size)
            },
            recognize = { transcript("恢复", 0, it.size) },
            enqueueSpeakers = { _, _, _, _, _, _ -> },
        ))
        assertEquals(1, scans)
        assertEquals("恢复", SessionStore.locked(context) { MemoryStore.read(it, id) }?.text)
    }

    private inner class Capture(detector: SpeechSegmenter = SpeechSegmenter(probability = { block ->
        if (block.any { it > 0.08f }) 1f else 0f
    })) {
        val created = mutableListOf<AmbientChunk>()
        val enqueued = mutableListOf<String>()
        var now = System.currentTimeMillis() + 60_000
            private set
        val window = AmbientCaptureWindow(detector,
            create = { AmbientChunk.create(context, "session", it).also(created::add) },
            enqueue = { enqueued.add(it) },
        )

        fun feed(frame: ShortArray) {
            window.accept(frame, frame.size, now)
            now += frame.size / 16
        }

        fun finish(split: Boolean = false, keepQuietPreRoll: Boolean = true) =
            window.finish(now, split, keepQuietPreRoll)
    }

    private fun transcript(text: String, start: Int, end: Int) =
        TimedTranscript(text, listOf(TimedText(text, start, end)), aligned = true)

    private companion object {
        const val FRAME = 512
        val SILENCE = ShortArray(FRAME)
        val QUIET = ShortArray(FRAME) { 327 }
        val VOICE = ShortArray(FRAME) { 10_000 }
    }
}
