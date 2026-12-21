package com.locusable.admh

import androidx.lifecycle.withResumed
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import com.locusable.admh.capture.*
import com.locusable.admh.data.settings.HighlightVocabulary
import com.locusable.admh.ui.components.LocalHighlightVocabulary
import com.locusable.admh.ui.components.AppDialog
import com.locusable.admh.speech.*
import com.locusable.admh.ui.settings.AppUpdateHost
import com.locusable.admh.ui.settings.ModelDownloadCard
import com.locusable.admh.ui.theme.AdmhTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MainActivity : androidx.appcompat.app.AppCompatActivity() {
    companion object {
        internal const val ACTION_OPEN_SETTINGS = "com.locusable.admh.OPEN_SETTINGS"
        internal const val ACTION_OPEN_PAGES = "com.locusable.admh.OPEN_PAGES"
        internal const val ACTION_OPEN_JOURNAL = "com.locusable.admh.OPEN_JOURNAL"
        internal const val ACTION_OPEN_PAGE = "$ACTION_OPEN_PAGES.ITEM"
    }
    private var awaitingStorage = false
    private val appUpdate get() = (application as AdmhApplication).appUpdate
    private var generation by mutableIntStateOf(0)
    private var showSpeech by mutableStateOf(false)
    override fun onResume() {
        super.onResume()
        com.locusable.admh.location.LocationPreference.refresh()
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
        if (intent.action == Intent.ACTION_MAIN || intent.identifier != null) return
        showSpeech = false
        generation++
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("navigationGeneration", generation)
        outState.putBoolean("speechDialog", showSpeech)
        super.onSaveInstanceState(outState)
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
        showSpeech = savedInstanceState?.getBoolean("speechDialog") == true
        awaitingStorage = !com.locusable.admh.data.AppStorage.available()
        if (!awaitingStorage) (application as AdmhApplication).initializeStorage()
        enableEdgeToEdge()
        setContent { AdmhTheme {
            com.locusable.admh.ui.settings.AiSetupGate(storageAvailable = !awaitingStorage) {
            CompositionLocalProvider(LocalHighlightVocabulary provides HighlightVocabulary.rememberTerms()) {
            key(generation) {
                com.locusable.admh.ui.memory.JournalApp(
                    chat = androidx.lifecycle.ViewModelProvider(this@MainActivity)[com.locusable.admh.ui.memory.JournalChatModel::class.java],
                    openSettings = intent.action == ACTION_OPEN_SETTINGS,
                    openPages = intent.action in setOf(ACTION_OPEN_PAGES, ACTION_OPEN_PAGE),
                    initialId = intent.data?.takeIf { it.scheme == "admh" && it.host in setOf("block","page") }
                        ?.pathSegments?.singleOrNull(),
                    capture = ::toggleCapture,
                    checkUpdate = { appUpdate.check(manual = true) },
                )
            }
            val speechState by SpeechModelStore.get(this@MainActivity).state.collectAsState()
            if (showSpeech) AppDialog(onDismissRequest = { showSpeech = false },
                title = appText(R.string.speech_model),
                text = { Column { ModelDownloadCard(SpeechModelStore.get(this@MainActivity)) } },
                confirmButton = { TextButton(onClick = {
                    showSpeech = false
                    if (speechState == ModelState.Ready) toggleCapture(true)
                }) { Text(appText(if (speechState == ModelState.Ready) R.string.start_recording else R.string.cancel)) } })
            }
            AppUpdateHost(this@MainActivity, lifecycle, appUpdate, blockedByDialog = showSpeech)
            }
        } }
    }
}
