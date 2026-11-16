package com.locusable.cuip

import android.Manifest
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.reminders.ReminderManager
import com.locusable.cuip.ui.AppContent
import com.locusable.cuip.ui.assistant.VoiceViewModel
import com.locusable.cuip.ui.theme.CuipTheme
import kotlinx.coroutines.launch

class MainActivity : androidx.appcompat.app.AppCompatActivity() {
    companion object {
        internal const val ACTION_OPEN_SETTINGS = "com.locusable.cuip.OPEN_SETTINGS"
        internal const val ACTION_OPEN_NOTES = "com.locusable.cuip.OPEN_NOTES"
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
        else if (intent.action == ACTION_OPEN_NOTES) settingsGeneration++
    }
    private var notificationsAllowed by mutableStateOf(false)
    private var exactAllowed by mutableStateOf(false)
    private val requestNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshReminders()
    }
    private fun refreshReminders() {
        notificationsAllowed = ReminderManager.notificationsAllowed(this)
        exactAllowed = ReminderManager.exactAllowed(this)
        lifecycleScope.launch { ReminderManager.recover(applicationContext) }
    }
    private fun openNotificationSettings() {
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            !getPreferences(MODE_PRIVATE).getBoolean("notificationRequested", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("notificationRequested", true).apply()
            requestNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, ReminderManager.CHANNEL))
    }
    private var recordings by mutableStateOf<List<CardRecord>>(emptyList())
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
        setContent {
            CuipTheme {
                com.locusable.cuip.ui.settings.AiSetupGate(
                    notificationsAllowed = notificationsAllowed, exactAllowed = exactAllowed,
                    assistantEnabled = assistantEnabled, onNotifications = ::openNotificationSettings,
                    onSetAssistant = ::selectAssistant,
                    onExactAlarm = {
                        if (android.os.Build.VERSION.SDK_INT >= 31) startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                            android.net.Uri.parse("package:$packageName")))
                    }) {
                    key(settingsGeneration) {
                        AppContent(
                                initialSettings = intent.action == ACTION_OPEN_SETTINGS,
                                onSetColor = voice::setRecordColor,
                                targetRecordId = targetRecordId,
                                onTargetHandled = { targetRecordId = null },
                                assistantEnabled = assistantEnabled,
                                recordings = recordings,
                                onArchive = { recording ->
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
