package com.locusable.cuip.speech

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import com.locusable.cuip.data.CardRepository
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class RecordingDraftTest {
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
            assertEquals(44L + pcm.size * 2, saved.audio.length())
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
