package com.locusable.cuip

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
            combine(RecordingStore.changes, EmbeddingModelStore.get(this@CuipApplication).state) { _, model -> model }
                .debounce(1500)
                .collect { model ->
                    if (model == EmbeddingModelState.Ready) ContentVectorWorker.enqueue(this@CuipApplication)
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
