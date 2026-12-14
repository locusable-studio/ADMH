package com.locusable.admh

import com.locusable.admh.ui.memory.MemoryTimelineScreen

import androidx.lifecycle.withResumed
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.locusable.admh.capture.*
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.data.settings.HighlightVocabulary
import com.locusable.admh.ui.components.LocalHighlightVocabulary
import com.locusable.admh.ui.components.AppDialog
import com.locusable.admh.reminders.ReminderManager
import com.locusable.admh.speech.*
import com.locusable.admh.ui.AppContent
import com.locusable.admh.ui.assistant.AgentHomeScreen
import com.locusable.admh.ui.settings.AppUpdateHost
import com.locusable.admh.ui.settings.ModelDownloadCard
import com.locusable.admh.ui.assistant.ConversationViewModel
import com.locusable.admh.ui.theme.AdmhTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MainActivity : androidx.appcompat.app.AppCompatActivity() {
    companion object {
        internal const val ACTION_OPEN_SETTINGS = "com.locusable.admh.OPEN_SETTINGS"
        internal const val ACTION_OPEN_NOTES = "com.locusable.admh.OPEN_NOTES"
        internal const val ACTION_OPEN_MEMORY = "com.locusable.admh.OPEN_MEMORY"
        internal const val ACTION_OPEN_TOPIC = "$ACTION_OPEN_MEMORY.ITEM"
        internal const val ACTION_OPEN_RECOLLECTION = "$ACTION_OPEN_NOTES.ITEM"
    }
    private fun reminderRecordId(intent: Intent): String? =
        intent.data?.takeIf { it.scheme == "admh" && it.host == "record" }
            ?.pathSegments?.singleOrNull()

    private fun topicId(intent: Intent): String? =
        intent.data?.takeIf { intent.action == ACTION_OPEN_TOPIC && it.scheme == "admh" && it.host == "topic" }
            ?.pathSegments?.singleOrNull()

    private var awaitingStorage = false
    private val voice by lazy { ViewModelProvider(this)[ConversationViewModel::class.java] }
    private val appUpdate get() = (application as AdmhApplication).appUpdate
    private var generation by mutableIntStateOf(0)
    private var memoryOpen by mutableStateOf(false)
    private var memoryTopicId by mutableStateOf<String?>(null)
    private var showSpeech by mutableStateOf(false)
    private var records by mutableStateOf<List<CardRecord>>(emptyList())
    override fun onResume() {
        super.onResume()
        val storageAvailable = com.locusable.admh.data.AppStorage.available()
        if (!storageAvailable) {
            if (!awaitingStorage) recreate()
            return
        }
        if (awaitingStorage) {
            recreate()
            return
        }
        lifecycleScope.launch {
            AmbientRecorder.recoveryCompleted.await()
            lifecycle.withResumed {
                try { AmbientRecorder.resumeIfEnabled(this@MainActivity, intent.identifier) }
                catch (error: Exception) { AmbientRecorder.mutableState.value = CaptureState(error = error.message ?: appText(R.string.capture_interrupted)) }
            }
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent)
        if (intent.action in setOf(ACTION_OPEN_MEMORY, ACTION_OPEN_TOPIC)) openMemory(topicId(intent))
        else closeMemory()
        showSpeech = false
        generation++
    }
    private fun openMemory(topicId: String? = null) {
        memoryTopicId = topicId
        memoryOpen = true
    }

    private fun closeMemory() {
        memoryOpen = false
        memoryTopicId = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("navigationGeneration", generation)
        outState.putBoolean("memoryOpen", memoryOpen)
        outState.putString("memoryTopicId", memoryTopicId)
    }

    private fun startCapture() {
        try { AmbientRecorder.start(this) }
        catch (error: Exception) { AmbientRecorder.mutableState.value = CaptureState(error = error.message ?: appText(R.string.capture_interrupted)) }
    }
    private fun toggleCapture(start: Boolean) {
        if (!start) {
            lifecycleScope.launch {
                try { AmbientRecorder.stop(this@MainActivity) }
                catch (error: CancellationException) { throw error }
                catch (error: Exception) { android.util.Log.w("MemoryCapture", "Could not stop capture", error) }
            }
            return
        }
        if (!com.locusable.admh.capture.hasMemoryCapturePermissions(this)) {
            Toast.makeText(this, appText(R.string.capture_permission_required), Toast.LENGTH_LONG).show()
            return
        }
        if (SpeechModelStore.get(this).state.value != ModelState.Ready) { showSpeech = true; return }
        startCapture()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        generation = savedInstanceState?.getInt("navigationGeneration") ?: 0
        if (!com.locusable.admh.data.AppStorage.available()) {
            awaitingStorage = true
            setContent { AdmhTheme {
                com.locusable.admh.ui.settings.AiSetupScreen(storageAvailable = false, onFinish = {})
            } }
            return
        }
        (application as AdmhApplication).initializeStorage()
        if (intent.action == android.service.quicksettings.TileService.ACTION_QS_TILE_PREFERENCES) {
            closeMemory()
        } else if (savedInstanceState?.containsKey("memoryOpen") == true) {
            if (savedInstanceState.getBoolean("memoryOpen")) openMemory(savedInstanceState.getString("memoryTopicId"))
        } else if (intent.action in setOf(ACTION_OPEN_MEMORY, ACTION_OPEN_TOPIC)) {
            openMemory(topicId(intent))
        }

        enableEdgeToEdge()
        lifecycleScope.launch { voice.recordings.collect { records = it } }
        setContent { AdmhTheme {
            CompositionLocalProvider(LocalHighlightVocabulary provides HighlightVocabulary.rememberTerms()) {
            com.locusable.admh.ui.settings.AiSetupGate {
            Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().then(if (memoryOpen) Modifier.clearAndSetSemantics { } else Modifier)) {
            key(generation) {
                val historyClear by voice.historyClear.collectAsState()
                AppContent(assistantEnabled = true, recordings = records,
                    onArchive = {}, onSetAssistant = {},
                    initialSettings = intent.action == ACTION_OPEN_SETTINGS,
                    initialNoteId = reminderRecordId(intent),
                    initialLibrary = intent.action in setOf(ACTION_OPEN_NOTES, ACTION_OPEN_RECOLLECTION),
                    onCheckUpdate = { appUpdate.check(manual = true) },
                    clearConversationInProgress = historyClear.inProgress,
                    onClearConversation = voice::clearConversation,
                    home = { padding, settings, notes, prerequisites ->
                        AgentHomeScreen(voice, padding, settings, notes, { openMemory() }, ::toggleCapture, prerequisites)
                    })
            }
            }
            if (memoryOpen) {
                androidx.activity.compose.BackHandler { closeMemory() }
                key(generation) {
                    MemoryTimelineScreen(initialTopicId = memoryTopicId, onTopicDismissed = { memoryTopicId = null },
                        onBack = ::closeMemory)
                }
            }
            val speechState by SpeechModelStore.get(this@MainActivity).state.collectAsState()
            if (showSpeech) AppDialog(onDismissRequest = { showSpeech = false },
                title = appText(R.string.speech_model),
                text = { Column { ModelDownloadCard(SpeechModelStore.get(this@MainActivity), standalone = true) } },
                confirmButton = { TextButton(onClick = {
                    showSpeech = false
                    if (speechState == ModelState.Ready) toggleCapture(true)
                }) { Text(appText(if (speechState == ModelState.Ready) R.string.start_recording else R.string.cancel)) } })
            }
            AppUpdateHost(this@MainActivity, lifecycle, appUpdate, blockedByDialog = showSpeech)
            }
            }
        } }
    }
}
