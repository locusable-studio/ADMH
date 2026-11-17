package com.locusable.admh

import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.capture.MemoryVectorWorker

import android.app.Application
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.application.intake.IntakeWorker
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.index.VectorIndexWorker
import com.locusable.admh.data.migration.DataMigration
import com.locusable.admh.data.settings.AssistantPreferences
import com.locusable.admh.reminders.ReminderManager
import com.locusable.admh.speech.*
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.symbols.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class CuipApplication : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level != TRIM_MEMORY_UI_HIDDEN) {
            SenseVoiceEngine.releaseForMemoryPressure()
            SymbolMatcher.releaseForMemoryPressure()
            com.locusable.admh.speaker.SpeakerEngine.releaseForMemoryPressure()
        }
    }

    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        AppLanguage.initialize(this)
        if (getProcessName() != packageName) return
        scope.launch {
            com.locusable.admh.capture.AmbientRecorder.recover(this@CuipApplication)
            com.locusable.admh.speaker.MemorySpeakerJobs.kick(this@CuipApplication)
            com.locusable.admh.capture.MemoryProcessingWorker.schedule(this@CuipApplication)
            com.locusable.admh.capture.MemoryProcessingWorker.recover(this@CuipApplication)
        }
        scope.launch {
            combine(com.locusable.admh.data.harness.ConversationVectors.changes,
                EmbeddingModelStore.get(this@CuipApplication).state) { _, model -> model }
                .debounce(1500)
                .collect { model ->
                    if (model == EmbeddingModelState.Ready)
                        com.locusable.admh.data.harness.ConversationVectorWorker.enqueue(this@CuipApplication)
                }
        }
        scope.launch {
            AiSettings.changes.collect {
                val ready = AiSettings.ready(this@CuipApplication)
                CardRepository.list(this@CuipApplication).filter { !it.archived && (it.aiState in setOf("pending", "awaiting_model") ||
                    (!ready && it.harnessSessionId.isNotBlank() && it.aiState == "needs_confirmation")) }.forEach { record ->
                    if (record.harnessSessionId.isNotBlank() && (!ready || record.aiState == "awaiting_model")) {
                        com.locusable.admh.data.harness.HarnessStore.finishInput(this@CuipApplication, record, appText(R.string.chat_ai_setup_required))
                    } else if (ready) {
                        if (record.aiState == "awaiting_model") CardRepository.update(this@CuipApplication, record.id, record.revision) { it.put("aiState", "pending") }
                        IntakeWorker.enqueue(this@CuipApplication, record.id)
                    }
                }
            }
        }
        scope.launch {
            combine(CardRepository.changes, com.locusable.admh.data.memory.MemoryStore.changes, EmbeddingModelStore.get(this@CuipApplication).state) { _, _, model -> model }
                .debounce(1500)
                .collect { model ->
                    DataMigration.modelAvailable = model == EmbeddingModelState.Ready
                    VectorIndexWorker.enqueue(this@CuipApplication)
                    com.locusable.admh.capture.MemoryVectorWorker.enqueue(this@CuipApplication)
                }
        }
        scope.launch {
            combine(AssistantPreferences.revisions, SpeechModelStore.get(this@CuipApplication).state) { _, model ->
                AssistantPreferences.load(this@CuipApplication).warmSpeech && model == ModelState.Ready
            }.distinctUntilChanged().collect { enabled ->
                try { SenseVoiceEngine.setWarmModels(if (enabled) SpeechModelStore.get(this@CuipApplication) else null) }
                catch (error: CancellationException) { throw error }
                catch (_: Exception) { }
                catch (_: LinkageError) { }
            }
        }
        scope.launch {
            combine(AssistantPreferences.revisions, com.locusable.admh.speaker.SpeakerModelStore.get(this@CuipApplication).state) { _, model ->
                AssistantPreferences.load(this@CuipApplication).warmSpeaker && model == com.locusable.admh.speaker.SpeakerModelState.Ready
            }.distinctUntilChanged().collect { enabled ->
                try { com.locusable.admh.speaker.SpeakerEngine.setWarm(this@CuipApplication, enabled) }
                catch (error: CancellationException) { throw error }
                catch (error: Exception) { android.util.Log.w("SpeakerPreload", "Failed: ${error.javaClass.simpleName}") }
                catch (_: LinkageError) { android.util.Log.w("SpeakerPreload", "Native library unavailable") }
            }
        }
        scope.launch {
            combine(AssistantPreferences.revisions, EmbeddingModelStore.get(this@CuipApplication).state) { _, model ->
                AssistantPreferences.load(this@CuipApplication).warmEmbedding && model == EmbeddingModelState.Ready
            }.distinctUntilChanged().collect { enabled ->
                try { SymbolMatcher.setWarm(this@CuipApplication, enabled) }
                catch (error: CancellationException) { throw error }
                catch (error: Exception) { android.util.Log.w("EmbeddingPreload", "Failed: ${error.javaClass.simpleName}") }
                catch (_: LinkageError) { android.util.Log.w("EmbeddingPreload", "Native library unavailable") }
            }
        }
        ReminderManager.createChannel(this)


        androidx.work.WorkManager.getInstance(this).cancelUniqueWork("refresh-item-symbols")
        scope.launch {
            ReminderManager.recover(this@CuipApplication)
        }
    }
}
