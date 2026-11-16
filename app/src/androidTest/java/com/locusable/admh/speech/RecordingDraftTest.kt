package com.locusable.admh.speech

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import com.locusable.admh.data.CardRepository
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class RecordingDraftTest {
    @Test fun successfulTextSaveRemovesAudioEvenIfAiLaterFails() = runBlocking {
        isolated { context ->
            val draft = RecordingDraft.begin(context)
            val samples = FloatArray(1600) { .1f }
            draft.append(ShortArray(1600) { 3276 }, 1600)
            draft.finishAudio()
            val audio = File(context.noBackupFilesDir, "recording-drafts/${draft.id}/audio.pcm")
            val text = draft.recognize(samples) { "车停在负三层" }
            assertTrue(audio.isFile)
            try {
                assertEquals(draft.id, draft.save(context, samples, text))
                assertFalse(audio.exists())
                assertFalse(CardRepository.get(context, draft.id)!!.audio.exists())
                CardRepository.update(context, draft.id) { it.put("aiState", "error") }
                assertEquals(text, CardRepository.get(context, draft.id)!!.text)
                assertEquals(100, CardRepository.get(context, draft.id)!!.durationMillis)
                assertFalse(audio.exists())
            } finally { RecordingDraft.release(draft.id) }
        }
    }

    @Test fun recognitionFailureRetainsAudioForRecovery() = runBlocking {
        isolated { context ->
            val draft = RecordingDraft.begin(context)
            val samples = speechFixture()
            val pcm = samples.map { (it * 32768f).toInt().toShort() }.toShortArray()
            draft.append(pcm, pcm.size)
            draft.finishAudio()
            assertTrue(runCatching { draft.recognize(samples) { error("recognition unavailable") } }.isFailure)
            val audio = File(context.noBackupFilesDir, "recording-drafts/${draft.id}/audio.pcm")
            assertEquals(pcm.size * 2L, audio.length())
            assertNull(CardRepository.get(context, draft.id))
            RecordingDraft.release(draft.id)
            assertTrue(RecordingDraft.recoverOne(context, draft.id) { "恢复识别成功" })
            assertEquals("恢复识别成功", CardRepository.get(context, draft.id)!!.text)
            assertFalse(audio.exists())
        }
    }

    @Test fun rejectedTextSaveRetainsAudioAndCachedTranscript() = runBlocking {
        isolated { context ->
            val id = CardRepository.save(context, FloatArray(1600), "明天提醒取快递")!!
            CardRepository.update(context, id) { it.put("aiState", "needs_confirmation") }
            val draft = RecordingDraft.begin(context, CardRepository.get(context, id)!!)
            val samples = FloatArray(1600) { .1f }
            draft.append(ShortArray(1600) { 3276 }, 1600)
            draft.finishAudio()
            draft.recognize(samples) { "下午三点" }
            CardRepository.update(context, id) { it.put("aiState", "ready") }
            assertTrue(runCatching { draft.save(context, samples, "下午三点") }.isFailure)
            assertTrue(File(context.noBackupFilesDir, "recording-drafts/${draft.id}/audio.pcm").isFile)
            assertEquals("下午三点", draft.recognize(samples) { error("must use cached text") })
            assertEquals("明天提醒取快递", CardRepository.get(context, id)!!.text)
        }
    }

    private suspend fun isolated(test: suspend (Context) -> Unit) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(target.cacheDir, "draft-test-${System.nanoTime()}").apply { mkdirs() }
        val context = object : ContextWrapper(target) {
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(root, "no-backup").apply { mkdirs() }
        }
        try { withContext(Dispatchers.IO) { test(context) } }
        finally {
            File(context.noBackupFilesDir, "recording-drafts").listFiles().orEmpty().forEach {
                RecordingDraft.release(it.name)
                WorkManager.getInstance(target).cancelUniqueWork("recover-recording-${it.name}")
            }
            root.deleteRecursively()
        }
    }

    @Test fun recognizesWholeDraftOnceAndReusesWholeUtteranceCache() = runBlocking {
        isolated { context ->
            val draft = RecordingDraft.begin(context)
            val pcm = speechFixture().map { (it * 32768f).toInt().toShort() }.toShortArray()
            draft.append(pcm, pcm.size)
            draft.finishAudio()
            val samples = FloatArray(pcm.size) { pcm[it] / 32768f }
            val segmenter = SpeechSegmenter.create(context)
            segmenter.accept(samples, samples.size)
            val speech = segmenter.use { it.finish(samples.size)!! }
            draft.recognize(samples.copyOfRange(speech.start, speech.end)) { "完整的一段话" }
            RecordingDraft.release(draft.id)
            assertTrue(RecordingDraft.recoverOne(context, draft.id) { error("must reuse whole utterance") })
            val saved = CardRepository.get(context, draft.id)!!
            assertEquals("完整的一段话", saved.text)
            assertFalse(saved.audio.exists())
            assertFalse(File(context.noBackupFilesDir, "recording-drafts/${draft.id}").exists())
            assertTrue(RecordingDraft.recoverOne(context, draft.id) { error("already recovered") })
            assertEquals(1, CardRepository.list(context).size)
        }
    }

    @Test fun committedRecordIsNotDuplicatedAfterCrashBeforeDraftRemoval() = runBlocking {
        isolated { context ->
            val draft = RecordingDraft.begin(context)
            val pcm = ShortArray(8000) { 327 }
            draft.append(pcm, pcm.size)
            draft.finishAudio()
            CardRepository.save(context, FloatArray(pcm.size) { pcm[it] / 32768f }, "原始记录", draft.id)
            RecordingDraft.release(draft.id)
            assertTrue(RecordingDraft.recoverOne(context, draft.id) { error("must not decode committed record") })
            val saved = CardRepository.list(context)
            assertEquals(1, saved.size)
            assertEquals(draft.id, saved.single().id)
            assertEquals("原始记录", saved.single().text)
        }
    }

    @Test fun activeCaptureIsNotRecoveredAndEmptyCaptureIsDiscarded() = runBlocking {
        isolated { context ->
            val draft = RecordingDraft.begin(context)
            draft.append(ShortArray(8000), 8000)
            draft.finishAudio()
            assertFalse(RecordingDraft.recoverOne(context, draft.id) { error("active capture") })
            RecordingDraft.release(draft.id)
            assertTrue(RecordingDraft.recoverOne(context, draft.id) { error("silence must not decode") })
            assertTrue(CardRepository.list(context).isEmpty())
            assertFalse(File(context.noBackupFilesDir, "recording-drafts/${draft.id}").exists())
        }
    }

    @Test fun shortRecognizedSpeechSurvivesLongSilence() = runBlocking {
        isolated { context ->
            val draft = RecordingDraft.begin(context)
            val pcm = ShortArray(240_000) { if (it < 8000) 327 else 0 }
            draft.append(pcm, pcm.size)
            draft.finishAudio()
            RecordingDraft.release(draft.id)
            assertTrue(RecordingDraft.recoverOne(context, draft.id) { "有效的短句" })
            assertEquals("有效的短句", CardRepository.get(context, draft.id)!!.text)
        }
    }
}
