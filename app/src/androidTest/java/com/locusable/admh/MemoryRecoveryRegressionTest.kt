package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.locusable.admh.application.memory.MemoryProcessingWorker
import com.locusable.admh.capture.AmbientChunk
import com.locusable.admh.capture.drainAmbientChunks
import com.locusable.admh.capture.recoverTranscriptionOnModelReady
import com.locusable.admh.capture.shouldRetryAmbientTranscription
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.settings.StoragePreferences
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.speech.ModelState
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MemoryRecoveryRegressionTest {
    private lateinit var root: File
    private lateinit var context: Context
    private val day = MemoryDay(LocalDate.of(2025, 1, 13), ZoneId.systemDefault())

    @Before fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        root = Files.createTempDirectory(app.cacheDir.toPath(), "memory-recovery-").toFile()
        context = object : ContextWrapper(app) {
            override fun getFilesDir() = root
        }
    }

    @After fun tearDown() {
        RecordingDatabase.get(context).close()
        root.deleteRecursively()
    }

    @Test fun emptyOnboardingFileStartsWithDefaultsAndCanBeSaved() {
        val settings = AppStorage.directory(context, "settings")
        val file = File(settings, "onboarding.json")
        assertTrue(file.createNewFile())
        val preferences = StoragePreferences.get(context, "onboarding")
        assertFalse(preferences.getBoolean("memory_setup_complete", false))
        assertTrue(preferences.edit().putBoolean("memory_setup_complete", true).commit())
        assertTrue(org.json.JSONObject(file.readText()).getBoolean("memory_setup_complete"))
        val language = File(settings, "language.json")
        language.writeText("""{"tags":"zh-CN"}""")
        assertEquals("zh-CN", StoragePreferences.get(context, "language").getString("tags", ""))
    }

    @Test fun journalScheduleRetiresOldExtractionAndKeepsOnePeriodicJob() {
        val manager = WorkManager.getInstance(context)
        val old = PeriodicWorkRequestBuilder<MemoryProcessingWorker>(30, TimeUnit.MINUTES)
            .setInitialDelay(30, TimeUnit.MINUTES).build()
        manager.enqueueUniquePeriodicWork("memory-card-extraction-periodic", ExistingPeriodicWorkPolicy.UPDATE, old)
            .result.get(10, TimeUnit.SECONDS)
        repeat(2) { MemoryProcessingWorker.schedule(context) }
        val deadline = android.os.SystemClock.elapsedRealtime() + 10_000
        do {
            val retired = manager.getWorkInfosForUniqueWork("memory-card-extraction-periodic")
                .get(10, TimeUnit.SECONDS)
            val current = manager.getWorkInfosForUniqueWork("memory-processing-queue")
                .get(10, TimeUnit.SECONDS).filterNot { it.state.isFinished }
            if (retired.all { it.state == WorkInfo.State.CANCELLED } && current.size == 1) return
            Thread.sleep(50)
        } while (android.os.SystemClock.elapsedRealtime() < deadline)
        fail("Expected just one active journal schedule and no extraction schedule")
    }

    @Test fun audioRetentionRequiresExplicitOptInAtCapture() = runBlocking {
        val settings=com.locusable.admh.data.settings.AssistantPreferences
        val options=settings.load(context)
        assertFalse(options.retainAudio)
        val at=System.currentTimeMillis()
        fun chunk(time: Long)=AmbientChunk.create(context,"recording",time).use {
            it.append(ShortArray(1600),1600)
            it.id
        }
        val first=chunk(at)
        settings.save(context,options.copy(retainAudio=true))
        val second=chunk(at+1000)
        for (id in listOf(first,second)) AmbientChunk.processAligned(context,id,segment={ null },
            enqueueSpeakers={ _,_,_,_,_,_ -> })
        val dir=com.locusable.admh.data.AppStorage.directory(context,"recordings/retained")
        assertFalse(java.io.File(dir,"$first.pcm").exists())
        assertEquals(3200L,java.io.File(dir,"$second.pcm").length())
    }

    @Test fun newChunkDrainsRetainedPredecessorInOrder() = runBlocking {
        val at = System.currentTimeMillis()
        fun closedChunk(offset: Long) = AmbientChunk.create(context, "session", at + offset).use { it.id }
        val first = closedChunk(0)
        var attempt = 0
        do {
            assertFalse(drainAmbientChunks(AmbientChunk.pending(context), through = first, process = {
                throw IOException("Temporary transcription failure")
            }))
        } while (shouldRetryAmbientTranscription(attempt++, previouslyCapped = false))
        assertEquals(listOf(first), AmbientChunk.pending(context))

        val second = closedChunk(1000)
        val later = closedChunk(2000)
        val processed = mutableListOf<String>()
        assertTrue(drainAmbientChunks(AmbientChunk.pending(context), through = second, process = { id ->
            processed += id
            AmbientChunk.processAligned(context, id, enqueueSpeakers = { _, _, _, _, _, _ -> })
        }))
        assertEquals(listOf(first, second), processed)
        assertEquals(listOf(later), AmbientChunk.pending(context))
    }

    @Test fun modelRecoveryRetriesRetainedAudioWithoutNewRecording() = runBlocking {
        val retained = AmbientChunk.create(context, "stopped-session", System.currentTimeMillis()).use { it.id }
        var recoveries = 0
        val modelStates = flow {
            emit(ModelState.Failed("Model unavailable"))
            emit(ModelState.Downloading(1))
            emit(ModelState.Verifying)
            assertEquals(listOf(retained), AmbientChunk.pending(context))
            emit(ModelState.Ready)
            emit(ModelState.Ready)
        }
        recoverTranscriptionOnModelReady(modelStates) {
            recoveries++
            assertTrue(drainAmbientChunks(AmbientChunk.pending(context), process = { id ->
                AmbientChunk.processAligned(context, id, enqueueSpeakers = { _, _, _, _, _, _ -> })
            }))
        }
        assertEquals(1, recoveries)
        assertTrue(AmbientChunk.pending(context).isEmpty())
    }

}
