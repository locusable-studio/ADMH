package com.locusable.cuip

import android.Manifest
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.media.MediaPlayer
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import com.locusable.cuip.speech.SavedRecording
import com.locusable.cuip.speech.VoiceViewModel
import android.provider.Settings
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.Toast
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.locusable.cuip.ui.theme.CuipTheme

class MainActivity : androidx.appcompat.app.AppCompatActivity() {
    companion object {
        internal const val ACTION_OPEN_SETTINGS = "com.locusable.cuip.OPEN_SETTINGS"
        private const val STATE_SETTINGS_GENERATION = "settings_generation"
    }

    private var settingsGeneration by mutableIntStateOf(0)
    private val voice by lazy { ViewModelProvider(this)[VoiceViewModel::class.java] }
    private fun openSettingsHome() {
        targetRecordId = null
        settingsGeneration++
    }

    private var targetRecordId by mutableStateOf<String?>(null)
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        targetRecordId = intent.getStringExtra("recordId")
        if (intent.action == ACTION_OPEN_SETTINGS) openSettingsHome()
    }
    private var notificationsAllowed by mutableStateOf(false)
    private var exactAllowed by mutableStateOf(false)
    private val requestNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshReminders()
    }
    private fun refreshReminders() {
        notificationsAllowed = com.locusable.cuip.reminders.ReminderManager.notificationsAllowed(this)
        exactAllowed = com.locusable.cuip.reminders.ReminderManager.exactAllowed(this)
        lifecycleScope.launch { com.locusable.cuip.reminders.ReminderManager.recover(applicationContext) }
    }
    private fun openNotificationSettings() {
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            !getPreferences(MODE_PRIVATE).getBoolean("notificationRequested", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("notificationRequested", true).apply()
            requestNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, com.locusable.cuip.reminders.ReminderManager.CHANNEL))
    }
    private var recordings by mutableStateOf<List<SavedRecording>>(emptyList())
    private var player: MediaPlayer? = null
    private var playingId by mutableStateOf<String?>(null)
    private var playbackPosition by mutableStateOf(0)
    private var playbackLoading by mutableStateOf(false)
    private var playbackPaused by mutableStateOf(false)
    private var assistantEnabled by mutableStateOf(false)
    private var showAssistantHelp by mutableStateOf(false)
    private val requestAssistant = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        refreshAssistantStatus()
        showAssistantHelp = !assistantEnabled
    }

    override fun onResume() {
        super.onResume()
        refreshAssistantStatus()
        refreshReminders()
    }

    override fun onStop() {
        player?.release()
        player = null
        playingId = null
        playbackLoading = false
        super.onStop()
    }

    private fun play(recording: SavedRecording) {
        if (playingId == recording.id) {
            if (playbackLoading) return
            player?.let {
                if (playbackPaused) it.start() else it.pause()
                playbackPaused = !playbackPaused
                playbackPosition = it.currentPosition
            }
            return
        }
        playbackPaused = false
        player?.release()
        playbackPosition = 0
        playingId = recording.id
        playbackLoading = true
        val next = MediaPlayer()
        player = next
        try {
            next.setDataSource(recording.audio.absolutePath)
            next.setOnPreparedListener {
                if (player === it) { playbackLoading = false; it.start() }
            }
            next.setOnCompletionListener {
                if (player === it) { player = null; playingId = null; playbackPosition = 0 }
                it.release()
            }
            next.setOnErrorListener { media, _, _ ->
                if (player === media) { player = null; playingId = null; playbackLoading = false }
                media.release()
                Toast.makeText(this, appText(R.string.cannot_play), Toast.LENGTH_SHORT).show()
                true
            }
            next.prepareAsync()
        } catch (_: Exception) {
            next.release()
            player = null
            playingId = null
            playbackLoading = false
            Toast.makeText(this, appText(R.string.cannot_open_audio), Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshAssistantStatus() {
        assistantEnabled = android.service.voice.VoiceInteractionService.isActiveService(this, android.content.ComponentName(this, CuipVoiceService::class.java))
    }

    private fun openAssistantSettings() {
        for (action in listOf(Settings.ACTION_VOICE_INPUT_SETTINGS,
            Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) {
            try {
                startActivity(Intent(action))
                return
            } catch (_: ActivityNotFoundException) {
                continue
            }
        }
        Toast.makeText(this, appText(R.string.select_assistant), Toast.LENGTH_LONG).show()
    }

    private fun selectAssistant() {
        val roles = getSystemService(RoleManager::class.java)
        if (roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && !roles.isRoleHeld(RoleManager.ROLE_ASSISTANT)) {
            try {
                requestAssistant.launch(roles.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT))
            } catch (_: ActivityNotFoundException) {
                openAssistantSettings()
            }
        } else {
            openAssistantSettings()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsGeneration = savedInstanceState?.getInt(STATE_SETTINGS_GENERATION)
            ?: if (intent.action == ACTION_OPEN_SETTINGS) 1 else 0
        targetRecordId = intent.getStringExtra("recordId")
        enableEdgeToEdge()
        lifecycleScope.launch {
            voice.recordings.collect { recordings = it }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                while (true) {
                    kotlinx.coroutines.delay(if (player == null) 1000 else 200)
                    if (!playbackLoading) playbackPosition = player?.currentPosition ?: 0
                }
            }
        }
        setContent {
            CuipTheme {
                com.locusable.cuip.ai.AiSetupGate(
                    notificationsAllowed = notificationsAllowed, exactAllowed = exactAllowed,
                    assistantEnabled = assistantEnabled, onNotifications = ::openNotificationSettings,
                    onSetAssistant = ::selectAssistant,
                    onExactAlarm = {
                        if (android.os.Build.VERSION.SDK_INT >= 31) startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                            android.net.Uri.parse("package:$packageName")))
                    }) {
                    key(settingsGeneration) {
                        LibraryScreen(
                                targetRecordId = targetRecordId,
                                onTargetHandled = { targetRecordId = null },
                                assistantEnabled = assistantEnabled,
                                recordings = recordings,
                                playingId = playingId,
                                playbackPosition = playbackPosition,
                                playbackLoading = playbackLoading,
                                playbackPaused = playbackPaused,
                                onPlay = ::play,
                                onArchive = { recording ->
                                    if (playingId == recording.id) {
                                        player?.release()
                                        player = null
                                        playingId = null
                                        playbackLoading = false
                                    }
                                    lifecycleScope.launch {
                                        try { voice.archiveRecord(recording.id) }
                                        catch (_: Exception) { Toast.makeText(this@MainActivity, appText(R.string.archive_failed), Toast.LENGTH_SHORT).show() }
                                    }
                                },
                                onSetAssistant = ::selectAssistant,
                                notificationsAllowed = notificationsAllowed,
                                exactAllowed = exactAllowed,
                                onNotifications = ::openNotificationSettings,
                                onExactAlarm = {
                                    if (android.os.Build.VERSION.SDK_INT >= 31) startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                        android.net.Uri.parse("package:$packageName")))
                                }
                        )
                    }
                    if (showAssistantHelp) {
                        AlertDialog(
                            onDismissRequest = { showAssistantHelp = false },
                            title = { Text(appText(R.string.not_assistant)) },
                            text = { Text(appText(R.string.assistant_help)) },
                            confirmButton = {
                                TextButton(onClick = {
                                    showAssistantHelp = false
                                    openAssistantSettings()
                                }) { Text(appText(R.string.system_settings)) }
                            },
                            dismissButton = {
                                TextButton(onClick = { showAssistantHelp = false }) { Text(appText(R.string.later)) }
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(STATE_SETTINGS_GENERATION, settingsGeneration)
        super.onSaveInstanceState(outState)
    }
}
