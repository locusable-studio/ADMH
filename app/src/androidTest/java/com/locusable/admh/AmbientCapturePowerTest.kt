package com.locusable.admh

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.database.sqlite.SQLiteConstraintException
import android.media.MediaRecorder
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.capture.AmbientCaptureWindow
import com.locusable.admh.capture.AmbientChunk
import com.locusable.admh.capture.AmbientMicSignal
import com.locusable.admh.capture.AmbientMicUnavailable
import com.locusable.admh.capture.AmbientRecorder
import com.locusable.admh.capture.AmbientCaptureService
import com.locusable.admh.capture.CapturePhase
import com.locusable.admh.capture.CaptureState
import com.locusable.admh.capture.isCompetingMicInput
import com.locusable.admh.capture.runAmbientCaptureWithRetry
import com.locusable.admh.capture.streamAmbientMic
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.memory.JournalStore
import com.locusable.admh.speaker.SpeakerMatch
import com.locusable.admh.speaker.SpeakerSpan
import com.locusable.admh.speaker.SpeakerStore
import com.locusable.admh.speaker.SpeakerModelStore
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.settings.StoragePreferences
import com.locusable.admh.data.settings.SpeakerRecognitionPreferences
import com.locusable.admh.speech.SpeechSegment
import com.locusable.admh.speech.SpeechSegmenter
import com.locusable.admh.speech.TimedText
import com.locusable.admh.speech.TimedTranscript
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import org.json.JSONObject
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
        RecordingDatabase.get(context).close()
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

    @Test fun speakersRemainSeparateInJournalInput() = runBlocking {
        SpeakerRecognitionPreferences.setEnabled(context, true)
        SessionStore.locked(context) {
            it.execSQL("INSERT INTO speaker_profile(record_key,name,embedding,model_version,is_self,created_at) VALUES(?, '我', '', ?, 1, 0)",
                arrayOf(SpeakerStore.SELF_ID, SpeakerModelStore.VERSION))
        }
        val capture = Capture()
        capture.window.use {
            repeat(40) { capture.feed(VOICE) }
            capture.finish()
        }
        val boundary = 16 * FRAME
        assertTrue(AmbientChunk.processAligned(context, capture.enqueued.single(),
            recognize = { audio ->
                TimedTranscript("谁来发我来发", listOf(TimedText("谁来发", 0, boundary),
                    TimedText("我来发", boundary, audio.size)), aligned = true)
            },
            analyzeSpeakers = { audio ->
                listOf(SpeakerSpan(0, boundary, SpeakerMatch(SpeakerStore.SELF_ID, "matched", .8f, true), 0),
                    SpeakerSpan(boundary, audio.size, SpeakerMatch(status = "other"), 1))
            },
            enqueueSpeakers = { _, _, _, _, _, rows -> assertTrue(rows.isEmpty()) },
        ))
        val rows = SessionStore.locked(context) { JournalStore.pending(it, Long.MAX_VALUE, 10) }
        assertEquals(listOf("谁来发", "我来发"), rows.map { it.text })
        assertEquals(listOf(true, false), rows.map { it.json().getJSONObject("speaker").getBoolean("is_self") })
        assertNull(rows.last().speakerName)
    }

    @Test fun speakerCheckpointOnlyStoresAudioWhenEnabledAndResumesWithoutRetranscribing() = runBlocking {
        for (enabled in listOf(false, true)) {
            SpeakerRecognitionPreferences.setEnabled(context, enabled)
            val capture = Capture()
            capture.window.use {
                repeat(8) { capture.feed(VOICE) }
                capture.finish()
            }
            val id = capture.enqueued.single()
            var transcriptions = 0
            var speakerJobs = 0
            suspend fun process() = AmbientChunk.processAligned(context, id,
                recognize = { audio ->
                    transcriptions++
                    transcript("恢复转写", 0, audio.size)
                },
                analyzeSpeakers = {
                    assertTrue(enabled)
                    emptyList()
                },
                enqueueSpeakers = { _, audio, _, _, _, rows ->
                    speakerJobs++
                    assertEquals(8 * FRAME, audio.size)
                    assertEquals(VOICE[0] / 32768f, audio[0], 0f)
                    assertEquals("恢复转写", rows.single().text)
                },
            )
            SessionStore.locked(context) {
                it.execSQL("CREATE TRIGGER test_transcript_failure BEFORE INSERT ON ambient_memory BEGIN SELECT RAISE(ABORT, 'test transcript failure'); END")
            }
            try {
                assertTrue(runCatching { process() }.exceptionOrNull() is SQLiteConstraintException)
            } finally {
                SessionStore.locked(context) { it.execSQL("DROP TRIGGER test_transcript_failure") }
            }
            val metadata = File(capture.created.single().pcm.parentFile, "$id.json")
            val checkpoint = JSONObject(metadata.readText()).getJSONObject("aligned_prepared")
            assertEquals(enabled, checkpoint.getString("speaker_pcm").isNotEmpty())
            assertEquals(0, speakerJobs)
            assertTrue(process())
            assertEquals(1, transcriptions)
            assertEquals(if (enabled) 1 else 0, speakerJobs)
            assertEquals("恢复转写", SessionStore.locked(context) { MemoryStore.read(it, id) }?.text)
            assertFalse(metadata.exists())
        }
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

    @Test fun systemSilenceDrainsOldPcmAndResumesTheSameRecorder() = runBlocking {
        val capture = Capture()
        val signal = AmbientMicSignal()
        val paused = CompletableDeferred<Unit>()
        val resumed = CompletableDeferred<Unit>()
        var clock = 0L
        var opened = 0
        var reads = 0
        var accepted = 0
        var discarded = 0
        var gaps = 0
        capture.window.use {
            val listening = launch {
                runAmbientCaptureWithRetry(awaitAvailable = {}, onWaiting = { fail("A silenced recorder is still usable") }) {
                    opened++
                    streamAmbientMic(signal, refresh = {}, read = { discard ->
                        if (++reads == 7) signal.report(true)
                        if (discard) discarded++
                        FRAME
                    }, discardAfterGap = 3, onGap = {
                        gaps++
                        capture.finish(keepQuietPreRoll = false)
                        paused.complete(Unit)
                    }, healthy = {}, consume = { _, _ ->
                        capture.feed(VOICE)
                        if (++accepted == 12) {
                            capture.finish(keepQuietPreRoll = false)
                            resumed.complete(Unit)
                            awaitCancellation()
                        }
                    }, clock = { clock }, pause = { clock += it; yield() })
                }
            }
            try {
                withTimeout(3000) { paused.await() }
                assertEquals(6, accepted)
                assertEquals(1, capture.enqueued.size)
                signal.report(null)
                assertTrue(signal.current.silenced)
                clock += 90_000
                capture.skip(90_000)
                signal.report(false)
                withTimeout(3000) { resumed.await() }
                assertEquals(1, opened)
                assertEquals(1, gaps)
                assertEquals(3, discarded)
                assertEquals(16, reads)
                assertEquals(2, capture.enqueued.size)
            } finally { listening.cancelAndJoin() }
        }
        val times = capture.enqueued.map { it.substringBefore('-').toLong() }
        assertTrue(times[1] - times[0] >= 90_000)
    }

    @Test fun muteAndUnmuteDuringOneReadFlushesAForcedSplit() = runBlocking {
        val capture = Capture()
        val signal = AmbientMicSignal()
        val resumed = CompletableDeferred<Unit>()
        var clock = 0L
        var reads = 0
        var gaps = 0
        capture.window.use {
            repeat(6) { capture.feed(VOICE) }
            capture.finish(split = true)
            assertTrue(capture.window.awaitingContinuation)
            val listening = launch {
                streamAmbientMic(signal, refresh = {}, read = { discard ->
                    if (++reads == 1) { signal.report(true); signal.report(false) }
                    if (discard) 0 else FRAME
                }, discardAfterGap = 2, onGap = {
                    gaps++
                    capture.finish(keepQuietPreRoll = false)
                    assertFalse(capture.window.awaitingContinuation)
                }, healthy = {}, consume = { _, _ ->
                    assertEquals(3, reads)
                    resumed.complete(Unit)
                    awaitCancellation()
                }, clock = { clock }, pause = { clock += it; yield() })
            }
            try { withTimeout(3000) { resumed.await() } }
            finally { listening.cancelAndJoin() }
        }
        assertEquals(1, gaps)
        assertEquals(2, capture.enqueued.size)
    }

    @Test fun deadRecorderReopensOnlyAfterMicrophoneBecomesAvailable() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        val available = CompletableDeferred<Unit>()
        val delays = mutableListOf<Long>()
        var opened = 0
        val listening = launch {
            runAmbientCaptureWithRetry(awaitAvailable = {
                if (opened > 0) { waiting.complete(Unit); available.await() }
            }, onWaiting = {}, pause = { delays.add(it) }) {
                if (++opened == 1) {
                    streamAmbientMic(AmbientMicSignal(), refresh = {}, read = { android.media.AudioRecord.ERROR_DEAD_OBJECT },
                        discardAfterGap = 1, onGap = {}, healthy = {}, consume = { _, _ -> fail("Dead recorder supplied samples") })
                }
            }
        }
        try {
            withTimeout(3000) { waiting.await() }
            assertEquals(1, opened)
            available.complete(Unit)
            withTimeout(3000) { listening.join() }
            assertEquals(2, opened)
            assertEquals(listOf(1000L), delays)
        } finally { listening.cancelAndJoin() }
    }

    @Test fun cancelledCaptureCannotReopenOrResumeWhenTheMicrophoneReturns() = runBlocking {
        val signal = AmbientMicSignal().apply { report(true) }
        val waiting = CompletableDeferred<Unit>()
        var reads = 0
        val silenced = launch {
            streamAmbientMic(signal, refresh = {}, read = { ++reads }, discardAfterGap = 1,
                onGap = { waiting.complete(Unit) }, healthy = {}, consume = { _, _ -> fail("Stopped capture resumed") })
        }
        try { withTimeout(3000) { waiting.await() } }
        finally { silenced.cancelAndJoin() }
        signal.report(false)
        assertEquals(0, reads)

        val backoff = CompletableDeferred<Unit>()
        val retry = CompletableDeferred<Unit>()
        var opened = 0
        val reopening = launch {
            runAmbientCaptureWithRetry(awaitAvailable = {}, onWaiting = {}, pause = {
                backoff.complete(Unit)
                retry.await()
            }) { opened++; throw AmbientMicUnavailable("cannot open yet") }
        }
        try { withTimeout(3000) { backoff.await() } }
        finally { reopening.cancelAndJoin() }
        retry.complete(Unit)
        assertEquals(1, opened)
    }

    @Test fun firstWaitIsRecoverableAndMicResumptionDoesNotRewriteSettings() {
        val state = AmbientRecorder.mutableState
        val previous = state.value
        val settings = StoragePreferences.get(context, "ambient-capture")
        var changes = 0
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> changes++ }
        settings.registerOnSharedPreferenceChangeListener(listener)
        try {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
                state.value = CaptureState(CapturePhase.Starting, tileRequest = "tap")
                fun publish(phase: CapturePhase) {
                    AmbientRecorder.saveProgress(context, phase)
                    state.value = state.value.onMicrophone(phase)
                }
                publish(CapturePhase.Waiting)
                assertTrue(AmbientRecorder.requested(context))
                assertFalse(settings.getBoolean("active", false))
                publish(CapturePhase.Recording)
                assertTrue(settings.getBoolean("active", false))
                val saved = changes
                assertTrue(saved > 0)
                repeat(4) {
                    publish(CapturePhase.Waiting)
                    publish(CapturePhase.Recording)
                }
                assertEquals(saved, changes)
                state.value = CaptureState(CapturePhase.Stopping)
                AmbientRecorder.rememberEnabled(context, false)
                AmbientRecorder.saveProgress(context, CapturePhase.Recording)
                assertFalse(AmbientRecorder.requested(context))
            }
        } finally {
            settings.unregisterOnSharedPreferenceChangeListener(listener)
            state.value = previous
        }
    }

    @Test fun unavailableSettingsDoNotAbortMicrophoneProgress() {
        val state = AmbientRecorder.mutableState
        val previous = state.value
        val unavailable = object : ContextWrapper(context) {
            override fun getFilesDir(): File = throw java.io.IOException("Storage unavailable")
        }
        try {
            state.value = CaptureState(CapturePhase.Starting)
            AmbientRecorder.saveProgress(unavailable, CapturePhase.Recording)
            assertTrue(state.value.engaged)
            AmbientRecorder.saveProgress(context, CapturePhase.Recording)
            assertTrue(AmbientRecorder.requested(context))
        } finally { state.value = previous }
    }

    @Test fun stopDisablesPersistedCaptureBeforeSendingTheServiceCommand() = runBlocking {
        val state = AmbientRecorder.mutableState
        val previous = state.value
        var sent = false
        val serviceContext = object : ContextWrapper(context) {
            override fun startService(service: Intent): ComponentName? {
                assertEquals(AmbientCaptureService.STOP, service.action)
                assertFalse(AmbientRecorder.requested(this))
                assertTrue(state.value.stopping)
                sent = true
                state.value = CaptureState()
                return service.component
            }
        }
        try {
            AmbientRecorder.rememberEnabled(serviceContext, true)
            state.value = CaptureState(CapturePhase.Waiting)
            AmbientRecorder.stop(serviceContext)
            assertTrue(sent)
            assertFalse(AmbientRecorder.requested(serviceContext))
        } finally { state.value = previous }
    }

    @Test fun playbackCaptureDoesNotCountAsMicrophoneContention() {
        assertFalse(isCompetingMicInput(MediaRecorder.AudioSource.REMOTE_SUBMIX, silenced = false))
        assertFalse(isCompetingMicInput(MediaRecorder.AudioSource.MIC, silenced = true))
        assertTrue(isCompetingMicInput(MediaRecorder.AudioSource.MIC, silenced = false))
    }

    @Test fun retriesAreBoundedAndNonMicrophoneFailuresDoNotRetry() = runBlocking {
        val pauses = mutableListOf<Long>()
        var opened = 0
        val error = runCatching {
            runAmbientCaptureWithRetry(awaitAvailable = {}, onWaiting = {}, pause = { pauses.add(it) }) {
                opened++
                throw AmbientMicUnavailable("cannot open")
            }
        }.exceptionOrNull()
        assertTrue(error is AmbientMicUnavailable)
        assertEquals(5, opened)
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L), pauses)
        for (failure in listOf(SecurityException(), IllegalStateException("model unavailable"), java.io.IOException())) {
            assertSame(failure, runCatching {
                runAmbientCaptureWithRetry(awaitAvailable = {}, onWaiting = { fail("Non-microphone failure retried") }) { throw failure }
            }.exceptionOrNull())
        }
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

        fun skip(milliseconds: Long) { now += milliseconds }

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
