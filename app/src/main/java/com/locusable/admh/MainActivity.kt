package com.locusable.admh

import com.locusable.admh.ui.memory.MemoryTimelineScreen

import androidx.lifecycle.withResumed
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.locusable.admh.capture.*
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.reminders.ReminderManager
import com.locusable.admh.speech.*
import com.locusable.admh.ui.AppContent
import com.locusable.admh.ui.assistant.AgentHomeScreen
import com.locusable.admh.ui.settings.ModelDownloadCard
import com.locusable.admh.ui.assistant.ConversationViewModel
import com.locusable.admh.ui.theme.CuipTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MainActivity : androidx.appcompat.app.AppCompatActivity() {
    companion object {
        internal const val ACTION_OPEN_SETTINGS = "com.locusable.admh.OPEN_SETTINGS"
        internal const val ACTION_OPEN_NOTES = "com.locusable.admh.OPEN_NOTES"
        internal const val ACTION_OPEN_MEMORY = "com.locusable.admh.OPEN_MEMORY"
    }
    private var awaitingStorage = false
    private val voice by lazy { ViewModelProvider(this)[ConversationViewModel::class.java] }
    private var generation by mutableIntStateOf(0)
    private var memoryOpen by mutableStateOf(false)
    private var memoryBackTitle by mutableStateOf("")
    private var showSpeech by mutableStateOf(false)
    private var records by mutableStateOf<List<CardRecord>>(emptyList())
    private var notificationsAllowed by mutableStateOf(false)
    private var exactAllowed by mutableStateOf(false)
    private val recordingPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
        if (permissions.values.all { it }) startCapture()
        else AmbientRecorder.mutableState.value = CaptureState(error = appText(R.string.capture_permission_required))
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { refreshPermissions() }
    private fun refreshPermissions() {
        notificationsAllowed = ReminderManager.notificationsAllowed(this)
        exactAllowed = ReminderManager.exactAllowed(this)
    }
    override fun onResume() {
        super.onResume()
        if (awaitingStorage) {
            if (com.locusable.admh.data.AppStorage.available()) recreate()
            return
        }
        refreshPermissions()
        lifecycleScope.launch {
            AmbientRecorder.recoveryCompleted.await()
            lifecycle.withResumed {
                try { AmbientRecorder.resumeIfEnabled(this@MainActivity) }
                catch (error: Exception) { AmbientRecorder.mutableState.value = CaptureState(error = error.message ?: appText(R.string.capture_interrupted)) }
            }
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent)
        memoryOpen = intent.action == ACTION_OPEN_MEMORY
        memoryBackTitle = ""
        showSpeech = false
        generation++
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
                catch (_: Exception) { Toast.makeText(this@MainActivity, appText(R.string.capture_interrupted), Toast.LENGTH_LONG).show() }
            }
            return
        }
        if (SpeechModelStore.get(this).state.value != ModelState.Ready) { showSpeech = true; return }
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) recordingPermissions.launch(missing.toTypedArray()) else startCapture()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!com.locusable.admh.data.AppStorage.available()) {
            awaitingStorage = true
            setContent { MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.padding(24.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) {
                        Text(getString(R.string.storage_access_title), style = MaterialTheme.typography.headlineSmall)
                        Spacer(Modifier.height(16.dp))
                        Text(getString(R.string.storage_access_description))
                        Spacer(Modifier.height(24.dp))
                        var microphone by com.locusable.admh.ui.settings.rememberMicrophoneAllowed()
                        com.locusable.admh.ui.settings.SetupPermissionsPage(microphone) { microphone = it }
                    }
                }
            } }
            return
        }
        (application as AdmhApplication).initializeStorage()
        if (intent.action == ACTION_OPEN_MEMORY) memoryOpen = true

        enableEdgeToEdge()
        lifecycleScope.launch { voice.recordings.collect { records = it } }
        setContent { CuipTheme {
            com.locusable.admh.ui.settings.AiSetupGate {
            Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().then(if (memoryOpen) Modifier.clearAndSetSemantics { } else Modifier)) {
            key(generation) {
                AppContent(assistantEnabled = true, recordings = records,
                    onArchive = {}, onSetAssistant = {},
                    initialSettings = intent.action == ACTION_OPEN_SETTINGS,
                    notificationsAllowed = notificationsAllowed, exactAllowed = exactAllowed,
                    onNotifications = {
                        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                    }, onExactAlarm = {
                        if (android.os.Build.VERSION.SDK_INT >= 31) startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:$packageName")))
                    },
                    home = { padding, settings, notes, prerequisites ->
                        AgentHomeScreen(voice, padding, settings, notes, { memoryBackTitle = appText(R.string.home); memoryOpen = true }, ::toggleCapture, prerequisites)
                    })
            }
            }
            if (memoryOpen) {
                androidx.activity.compose.BackHandler { memoryOpen = false }
                MemoryTimelineScreen( memoryBackTitle.ifBlank { appText(R.string.home) }) { memoryOpen = false }
            }
            val speechState by SpeechModelStore.get(this@MainActivity).state.collectAsState()
            if (showSpeech) AlertDialog(onDismissRequest = { showSpeech = false },
                title = { Text(appText(R.string.speech_model)) },
                text = { Column { ModelDownloadCard(SpeechModelStore.get(this@MainActivity), standalone = true) } },
                confirmButton = { TextButton(onClick = {
                    showSpeech = false
                    if (speechState == ModelState.Ready) toggleCapture(true)
                }) { Text(appText(if (speechState == ModelState.Ready) R.string.start_recording else R.string.cancel)) } })
            }
            }
        } }
    }
}
