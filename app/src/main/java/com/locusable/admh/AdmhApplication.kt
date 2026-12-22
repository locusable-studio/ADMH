package com.locusable.admh

import android.app.Application
import androidx.work.ExistingWorkPolicy
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.ai.ResponseUsage
import com.locusable.admh.application.memory.BlockLinkWorker
import com.locusable.admh.application.memory.MemoryProcessingWorker
import com.locusable.admh.capture.AmbientRecorder
import com.locusable.admh.capture.MemoryVectorWorker
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.memory.JournalWork
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.settings.AssistantOptions
import com.locusable.admh.data.settings.AssistantPreferences
import com.locusable.admh.speech.*
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.symbols.*
import com.locusable.admh.ui.theme.ThemePreference
import com.locusable.admh.update.AppUpdateCoordinator
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class AdmhApplication : Application() {
    internal val appUpdate by lazy { AppUpdateCoordinator(this) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal fun refreshLocalizedWidgets() {
        scope.launch { com.locusable.admh.widget.refreshJournalWidgets(this@AdmhApplication) }
    }
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level != TRIM_MEMORY_UI_HIDDEN) {
            SenseVoiceEngine.releaseForMemoryPressure()
            SymbolMatcher.releaseForMemoryPressure()
            com.locusable.admh.speaker.SpeakerEngine.releaseForMemoryPressure()
        }
    }

    override fun onCreate() {
        super.onCreate()
        ResponseUsage.initialize(this)
        AppLanguage.initialize(this)
        if (getProcessName() == packageName) com.locusable.admh.widget.WidgetDateReceiver.register(this)
        initializeStorage()
    }

    private var initialized = false
    @OptIn(FlowPreview::class)
    internal fun initializeStorage() {
        if (initialized || !com.locusable.admh.data.AppStorage.available()) return
        initialized = true
        AppLanguage.initialize(this)
        if (getProcessName() != packageName) return
        scope.launch {
            AmbientRecorder.recover(this@AdmhApplication)
            com.locusable.admh.speaker.MemorySpeakerJobs.kick(this@AdmhApplication, ExistingWorkPolicy.KEEP)
            MemoryProcessingWorker.schedule(this@AdmhApplication)
        }
        scope.launch {
            AmbientRecorder.observeTranscriptionModel(this@AdmhApplication)
        }
        scope.launch {
            val app = this@AdmhApplication
            combine(com.locusable.admh.data.memory.JournalStore.changes.debounce(500),
                ThemePreference.modeState(app), ThemePreference.state(app)) { _, _, _ -> Unit }.collect {
                com.locusable.admh.widget.refreshJournalWidgets(this@AdmhApplication)
            }
        }
        val connectivity = getSystemService(android.net.ConnectivityManager::class.java)
        connectivity.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
            private var offline = connectivity.activeNetwork == null

            override fun onLost(network: android.net.Network) {
                offline = true
            }

            override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
                if (!caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                    offline = true
                    return
                }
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
                if (ready) {
                    if (it > 0) com.locusable.admh.data.memory.JournalWork.configurationChanged(this@AdmhApplication)
                    MemoryProcessingWorker.recover(this@AdmhApplication)
                }
            }
        }
        scope.launch {
            MemoryStore.journalArrivals.filter { it > 0 }.debounce(JournalWork.QUIET_MILLIS).collect {
                if (AiSettings.ready(this@AdmhApplication)) MemoryProcessingWorker.recover(this@AdmhApplication)
            }
        }
        scope.launch {
            MemoryStore.journalArrivals.filter { it > 0 }.map {
                try { SessionStore.read(this@AdmhApplication,JournalWork::fullHead) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            }.distinctUntilChanged().filter { it != null }.collect {
                if (AiSettings.ready(this@AdmhApplication)) MemoryProcessingWorker.recover(this@AdmhApplication)
            }
        }
        scope.launch {
            com.locusable.admh.data.memory.JournalVectors.changes.filter { it > 0 }.debounce(1500).collect {
                if (AiSettings.ready(this@AdmhApplication)) BlockLinkWorker.enqueue(this@AdmhApplication)
            }
        }
        scope.launch {
            var recovering = true
            combine(MemoryStore.changes, com.locusable.admh.data.memory.JournalVectors.changes,
                EmbeddingModelStore.get(this@AdmhApplication).state) { _, _, model -> model }
                .debounce(1500)
                .collect { model ->
                    val policy = if (recovering) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.APPEND_OR_REPLACE
                    MemoryVectorWorker.enqueue(this@AdmhApplication, policy)
                    recovering = false
                }
        }
        fun warmModels(select: (AssistantOptions) -> Boolean): Boolean = try {
            select(AssistantPreferences.load(this))
        } catch (_: IllegalStateException) {
            false
        } catch (_: SecurityException) {
            false
        }
        scope.launch {
            combine(AssistantPreferences.revisions, SpeechModelStore.get(this@AdmhApplication).state) { _, model ->
                warmModels { it.warmSpeech } && model == ModelState.Ready
            }.distinctUntilChanged().collect { enabled ->
                try { SenseVoiceEngine.setWarmModels(if (enabled) SpeechModelStore.get(this@AdmhApplication) else null) }
                catch (error: CancellationException) { throw error }
                catch (_: Exception) { }
                catch (_: LinkageError) { }
            }
        }
        scope.launch {
            combine(AssistantPreferences.revisions, com.locusable.admh.speaker.SpeakerModelStore.get(this@AdmhApplication).state) { _, model ->
                warmModels { it.warmSpeaker } && model == com.locusable.admh.speaker.SpeakerModelState.Ready
            }.distinctUntilChanged().collect { enabled ->
                try { com.locusable.admh.speaker.SpeakerEngine.setWarm(this@AdmhApplication, enabled) }
                catch (error: CancellationException) { throw error }
                catch (error: Exception) { android.util.Log.w("SpeakerPreload", "Failed: ${error.javaClass.simpleName}") }
                catch (_: LinkageError) { android.util.Log.w("SpeakerPreload", "Native library unavailable") }
            }
        }
        scope.launch {
            combine(AssistantPreferences.revisions, EmbeddingModelStore.get(this@AdmhApplication).state) { _, model ->
                warmModels { it.warmEmbedding } && model == EmbeddingModelState.Ready
            }.distinctUntilChanged().collect { enabled ->
                try { SymbolMatcher.setWarm(this@AdmhApplication, enabled) }
                catch (error: CancellationException) { throw error }
                catch (error: Exception) { android.util.Log.w("EmbeddingPreload", "Failed: ${error.javaClass.simpleName}") }
                catch (_: LinkageError) { android.util.Log.w("EmbeddingPreload", "Native library unavailable") }
            }
        }
    }
}
