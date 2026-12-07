package com.locusable.admh

import android.app.Application
import androidx.work.ExistingWorkPolicy
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.ai.ResponseUsage
import com.locusable.admh.application.intake.IntakeWorker
import com.locusable.admh.application.memory.MemoryProcessingWorker
import com.locusable.admh.capture.AmbientRecorder
import com.locusable.admh.capture.MemoryVectorWorker
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.index.VectorIndexWorker
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.index.IndexingStatus
import com.locusable.admh.data.session.ConversationVectorWorker
import com.locusable.admh.data.session.ConversationVectors
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.settings.AssistantPreferences
import com.locusable.admh.reminders.ReminderManager
import com.locusable.admh.reminders.ReminderRecoveryWorker
import com.locusable.admh.speech.*
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.symbols.*
import com.locusable.admh.update.AppUpdateCoordinator
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class AdmhApplication : Application() {
    internal val appUpdate by lazy { AppUpdateCoordinator(this) }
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
        ResponseUsage.initialize(this)
        AppLanguage.initialize(this)
        if (getProcessName() == packageName) com.locusable.admh.widget.WidgetDateReceiver.register(this)
        initializeStorage()
    }

    private var initialized = false
    internal fun initializeStorage() {
        if (initialized || !com.locusable.admh.data.AppStorage.available()) return
        initialized = true
        AppLanguage.initialize(this)
        if (getProcessName() != packageName) return
        scope.launch {
            AmbientRecorder.recover(this@AdmhApplication)
            RecordingDraft.recoverPending(this@AdmhApplication)
            com.locusable.admh.speaker.MemorySpeakerJobs.kick(this@AdmhApplication, ExistingWorkPolicy.KEEP)
            MemoryProcessingWorker.schedule(this@AdmhApplication)
        }
        scope.launch {
            AmbientRecorder.observeTranscriptionModel(this@AdmhApplication)
        }
        scope.launch {
            com.locusable.admh.data.memory.MemoryTopics.changes.debounce(500).collect {
                com.locusable.admh.widget.refreshMemoryWidgets(this@AdmhApplication, com.locusable.admh.widget.WidgetList.TOPICS)
            }
        }
        scope.launch {
            CardRepository.changes.debounce(500).collect {
                com.locusable.admh.widget.refreshMemoryWidgets(this@AdmhApplication, com.locusable.admh.widget.WidgetList.RECOLLECTIONS)
            }
        }
        scope.launch {
            var recovering = true
            combine(com.locusable.admh.data.session.ConversationVectors.changes,
                EmbeddingModelStore.get(this@AdmhApplication).state) { _, model -> model }
                .debounce(1500)
                .collect { model ->
                    if (model == EmbeddingModelState.Ready) {
                        val policy = if (recovering) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.APPEND_OR_REPLACE
                        ConversationVectorWorker.enqueue(this@AdmhApplication, policy)
                        recovering = false
                    }
                }
        }
        val connectivity = getSystemService(android.net.ConnectivityManager::class.java)
        connectivity.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
            private var offline = connectivity.activeNetwork == null

            override fun onLost(network: android.net.Network) {
                offline = true
            }

            override fun onAvailable(network: android.net.Network) {
                if (!offline) return
                offline = false
                scope.launch {
                    if (AiSettings.ready(this@AdmhApplication)) {
                        MemoryProcessingWorker.recover(this@AdmhApplication, reconnected = true)
                    }
                }
            }
        })
        scope.launch {
            AiSettings.changes.collect {
                val ready = AiSettings.ready(this@AdmhApplication)
                IntakeWorker.recover(this@AdmhApplication, ready)
                if (ready) MemoryProcessingWorker.recover(this@AdmhApplication)
            }
        }
        scope.launch {
            var recovering = true
            combine(CardRepository.changes, com.locusable.admh.data.memory.MemoryStore.changes, com.locusable.admh.data.memory.MemoryTopics.changes, EmbeddingModelStore.get(this@AdmhApplication).state) { _, _, _, model -> model }
                .debounce(1500)
                .collect { model ->
                    IndexingStatus.modelAvailable = model == EmbeddingModelState.Ready
                    val policy = if (recovering) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.APPEND_OR_REPLACE
                    VectorIndexWorker.enqueue(this@AdmhApplication, policy)
                    MemoryVectorWorker.enqueue(this@AdmhApplication, policy)
                    recovering = false
                }
        }
        scope.launch {
            combine(AssistantPreferences.revisions, SpeechModelStore.get(this@AdmhApplication).state) { _, model ->
                AssistantPreferences.load(this@AdmhApplication).warmSpeech && model == ModelState.Ready
            }.distinctUntilChanged().collect { enabled ->
                try { SenseVoiceEngine.setWarmModels(if (enabled) SpeechModelStore.get(this@AdmhApplication) else null) }
                catch (error: CancellationException) { throw error }
                catch (_: Exception) { }
                catch (_: LinkageError) { }
            }
        }
        scope.launch {
            combine(AssistantPreferences.revisions, com.locusable.admh.speaker.SpeakerModelStore.get(this@AdmhApplication).state) { _, model ->
                AssistantPreferences.load(this@AdmhApplication).warmSpeaker && model == com.locusable.admh.speaker.SpeakerModelState.Ready
            }.distinctUntilChanged().collect { enabled ->
                try { com.locusable.admh.speaker.SpeakerEngine.setWarm(this@AdmhApplication, enabled) }
                catch (error: CancellationException) { throw error }
                catch (error: Exception) { android.util.Log.w("SpeakerPreload", "Failed: ${error.javaClass.simpleName}") }
                catch (_: LinkageError) { android.util.Log.w("SpeakerPreload", "Native library unavailable") }
            }
        }
        scope.launch {
            combine(AssistantPreferences.revisions, EmbeddingModelStore.get(this@AdmhApplication).state) { _, model ->
                AssistantPreferences.load(this@AdmhApplication).warmEmbedding && model == EmbeddingModelState.Ready
            }.distinctUntilChanged().collect { enabled ->
                try { SymbolMatcher.setWarm(this@AdmhApplication, enabled) }
                catch (error: CancellationException) { throw error }
                catch (error: Exception) { android.util.Log.w("EmbeddingPreload", "Failed: ${error.javaClass.simpleName}") }
                catch (_: LinkageError) { android.util.Log.w("EmbeddingPreload", "Native library unavailable") }
            }
        }
        ReminderManager.createChannel(this)
        ReminderRecoveryWorker.enqueue(this)
    }
}
