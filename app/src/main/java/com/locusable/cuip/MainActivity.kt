package com.locusable.cuip

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.media.MediaPlayer
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import com.locusable.cuip.speech.RecordingStore
import com.locusable.cuip.speech.SavedRecording
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locusable.cuip.ui.theme.CuipTheme

class MainActivity : ComponentActivity() {
    private var targetRecordId by mutableStateOf<String?>(null)
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); targetRecordId = intent.getStringExtra("recordId") }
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
        lifecycleScope.launch { recordings = RecordingStore.list(applicationContext) }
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
            player?.release()
            player = null
            playingId = null
            playbackLoading = false
            return
        }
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
                Toast.makeText(this, "无法播放这条录音", Toast.LENGTH_SHORT).show()
                true
            }
            next.prepareAsync()
        } catch (_: Exception) {
            next.release()
            player = null
            playingId = null
            playbackLoading = false
            Toast.makeText(this, "无法打开录音", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshAssistantStatus() {
        assistantEnabled = getSystemService(RoleManager::class.java)
            .isRoleHeld(RoleManager.ROLE_ASSISTANT)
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
        Toast.makeText(this, "请在系统设置的默认应用中选择 Cuip", Toast.LENGTH_LONG).show()
    }

    private fun selectAssistant() {
        val roles = getSystemService(RoleManager::class.java)
        if (roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && !assistantEnabled) {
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
        targetRecordId = intent.getStringExtra("recordId")
        enableEdgeToEdge()
        lifecycleScope.launch {
            RecordingStore.changes.collect { recordings = RecordingStore.list(applicationContext) }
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
                com.locusable.cuip.ai.AiSetupGate {
                LibraryScreen(
                    targetRecordId = targetRecordId,
                    onTargetHandled = { targetRecordId = null },
                    assistantEnabled = assistantEnabled,
                    recordings = recordings,
                    playingId = playingId,
                    playbackPosition = playbackPosition,
                    playbackLoading = playbackLoading,
                    onPlay = ::play,
                    onArchive = { recording ->
                        if (playingId == recording.id) {
                            player?.release()
                            player = null
                            playingId = null
                            playbackLoading = false
                        }
                        lifecycleScope.launch {
                            try { RecordingStore.archive(applicationContext, recording.id) }
                            catch (_: Exception) { Toast.makeText(this@MainActivity, "归档失败，请重试", Toast.LENGTH_SHORT).show() }
                        }
                    },
                    onArchiveItem = { name, location ->
                        lifecycleScope.launch {
                            try {
                                RecordingStore.list(applicationContext).filter { !it.archived && it.category == "item" }.forEach {
                                    if (it.items.any { item -> !item.archived && item.name.trim() == name.trim() && item.location.trim() == location.trim() })
                                        RecordingStore.archive(applicationContext, it.id, name, location)
                                }
                            } catch (_: Exception) { Toast.makeText(this@MainActivity, "归档失败，请重试", Toast.LENGTH_SHORT).show() }
                        }
                    },
                    onPreview =
 { startActivity(Intent(this, AssistActivity::class.java)) },
                    onSetAssistant = ::selectAssistant,
                    notificationsAllowed = notificationsAllowed,
                    exactAllowed = exactAllowed,
                    onNotifications = ::openNotificationSettings,
                    onExactAlarm = {
                        if (android.os.Build.VERSION.SDK_INT >= 31) startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                            android.net.Uri.parse("package:$packageName")))
                    }
                )
                if (showAssistantHelp) {
                    AlertDialog(
                        onDismissRequest = { showAssistantHelp = false },
                        title = { Text("未设为默认数字助理") },
                        text = { Text("在系统设置中将 Cuip 设为默认数字助理，即可通过系统快捷方式录音。") },
                        confirmButton = {
                            TextButton(onClick = {
                                showAssistantHelp = false
                                openAssistantSettings()
                            }) { Text("打开系统设置") }
                        },
                        dismissButton = {
                            TextButton(onClick = { showAssistantHelp = false }) { Text("稍后") }
                        }
                    )
                }
                }
            }
        }
    }
}
