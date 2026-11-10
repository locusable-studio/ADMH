package com.locusable.cuip

import android.app.Application
import com.locusable.cuip.ai.AiSettings
import com.locusable.cuip.application.intake.IntakeWorker
import com.locusable.cuip.data.CardRepository
import com.locusable.cuip.data.index.VectorIndexWorker
import com.locusable.cuip.data.migration.DataMigration
import com.locusable.cuip.data.settings.AssistantPreferences
import com.locusable.cuip.reminders.ReminderManager
import com.locusable.cuip.speech.*
import com.locusable.cuip.speech.ModelState
import com.locusable.cuip.speech.SpeechModelStore
import com.locusable.cuip.symbols.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class CuipApplication : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level != TRIM_MEMORY_UI_HIDDEN) SenseVoiceEngine.releaseForMemoryPressure()
    }

    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        AppLanguage.initialize(this)
        if (getProcessName() != packageName) return
        scope.launch {
            AiSettings.changes.collect {
                if (AiSettings.ready(this@CuipApplication)) {
                    CardRepository.list(this@CuipApplication).filter { !it.archived && it.aiState in setOf("pending", "awaiting_model") }.forEach { record ->
                        if (record.aiState == "awaiting_model") CardRepository.update(this@CuipApplication, record.id, record.revision) { it.put("aiState", "pending") }
                        IntakeWorker.enqueue(this@CuipApplication, record.id)
                    }
                }
            }
        }
        scope.launch {
            combine(CardRepository.changes, EmbeddingModelStore.get(this@CuipApplication).state) { _, model -> model }
                .debounce(1500)
                .collect { model ->
                    DataMigration.modelAvailable = model == EmbeddingModelState.Ready
                    VectorIndexWorker.enqueue(this@CuipApplication)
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
        ReminderManager.createChannel(this)

        androidx.work.WorkManager.getInstance(this).cancelUniqueWork("refresh-item-symbols")
        scope.launch {
            ReminderManager.recover(this@CuipApplication)
        }
    }
}
