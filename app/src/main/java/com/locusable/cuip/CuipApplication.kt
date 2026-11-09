package com.locusable.cuip

import com.locusable.cuip.data.RecordingStore

import android.app.Application
import com.locusable.cuip.reminders.ReminderManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import com.locusable.cuip.speech.*
import com.locusable.cuip.symbols.*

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
            com.locusable.cuip.ai.AiSettings.changes.collect {
                if (com.locusable.cuip.ai.AiSettings.ready(this@CuipApplication)) {
                    RecordingStore.list(this@CuipApplication).filter { !it.archived && it.aiState in setOf("pending", "awaiting_model") }.forEach { record ->
                        if (record.aiState == "awaiting_model") RecordingStore.update(this@CuipApplication, record.id, record.revision) { it.put("aiState", "pending") }
                        com.locusable.cuip.ai.AnalysisWorker.enqueue(this@CuipApplication, record.id)
                    }
                }
            }
        }
        scope.launch {
            combine(RecordingStore.changes, EmbeddingModelStore.get(this@CuipApplication).state) { _, model -> model }
                .debounce(1500)
                .collect { model ->
                    DataMigration.modelAvailable = model == EmbeddingModelState.Ready
                    ContentVectorWorker.enqueue(this@CuipApplication)
                }
        }
        scope.launch {
            combine(AssistantPreferences.revisions, ModelStore.get(this@CuipApplication).state) { _, model ->
                AssistantPreferences.load(this@CuipApplication).warmSpeech && model == ModelState.Ready
            }.distinctUntilChanged().collect { enabled ->
                try { SenseVoiceEngine.setWarmModels(if (enabled) ModelStore.get(this@CuipApplication) else null) }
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
