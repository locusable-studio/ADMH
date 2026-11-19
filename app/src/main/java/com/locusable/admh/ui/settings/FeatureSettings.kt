package com.locusable.admh.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.capture.AmbientChunk
import com.locusable.admh.data.settings.AmbientAudioPreferences
import com.locusable.admh.data.settings.ChatHapticsPreferences
import com.locusable.admh.data.settings.HIDE_SHORT_MEMORIES
import com.locusable.admh.data.settings.SHOW_AUDIO_TAGS
import com.locusable.admh.data.settings.memoryDisplayPreferences
import com.locusable.admh.data.settings.rememberHideShortMemories
import com.locusable.admh.data.settings.rememberShowAudioTags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun FeatureSettings(onVocabulary: () -> Unit, onHighlightVocabulary: () -> Unit, onVoiceprint: () -> Unit) {
    val context = LocalContext.current
    val hideShort = rememberHideShortMemories()
    val showAudioTags = rememberShowAudioTags()
    val speakerRecognition = rememberSpeakerRecognitionEnabled()
    var chatHaptics by remember(context) { mutableStateOf(ChatHapticsPreferences.enabled(context)) }
    var deleteOriginalAudio by remember(context) {
        mutableStateOf(AmbientAudioPreferences.deleteAfterTranscription(context))
    }
    val scope = rememberCoroutineScope()
    var updatingAudioRetention by remember { mutableStateOf(false) }
    val automaticReminders = com.locusable.admh.data.settings.AutomaticReminderPreferences.rememberEnabled()
    Text(appText(R.string.features_speech_section), style = MaterialTheme.typography.titleSmall)
    SettingsGroup {
        SettingsRow(appText(R.string.custom_vocabulary), appText(R.string.custom_vocabulary_hint), onClick = onVocabulary)
        OptionSwitch(appText(R.string.speaker_recognition), appText(R.string.speaker_recognition_hint), speakerRecognition) {
            com.locusable.admh.data.settings.SpeakerRecognitionPreferences.setEnabled(context, it)
        }
        SettingsRow(appText(R.string.speakers), appText(R.string.speaker_manage), onClick = onVoiceprint)
    }
    Text(appText(R.string.features_memory_display_section), style = MaterialTheme.typography.titleSmall)
    SettingsGroup {
        OptionSwitch(appText(R.string.show_audio_tags), appText(R.string.show_audio_tags_hint), showAudioTags) {
            memoryDisplayPreferences(context).edit().putBoolean(SHOW_AUDIO_TAGS, it).apply()
        }
        OptionSwitch(appText(R.string.memory_short_filter), appText(R.string.memory_short_filter_hint), hideShort) {
            memoryDisplayPreferences(context).edit().putBoolean(HIDE_SHORT_MEMORIES, it).apply()
        }
        SettingsRow(appText(R.string.highlight_vocabulary), appText(R.string.highlight_vocabulary_hint), onClick = onHighlightVocabulary)
    }
    Text(appText(R.string.features_assistant_reminders_section), style = MaterialTheme.typography.titleSmall)
    SettingsGroup {
        OptionSwitch(appText(R.string.automatic_reminders), appText(R.string.automatic_reminders_hint), automaticReminders) {
            com.locusable.admh.data.settings.AutomaticReminderPreferences.setEnabled(context, it)
        }
        if (automaticReminders) AutomaticReminderAccess()
        OptionSwitch(appText(R.string.chat_haptics), appText(R.string.chat_haptics_hint), chatHaptics) {
            ChatHapticsPreferences.setEnabled(context, it)
            chatHaptics = it
        }
    }
    Text(appText(R.string.features_audio_retention_section), style = MaterialTheme.typography.titleSmall)
    SettingsGroup {
        OptionSwitch(appText(R.string.delete_original_audio), appText(R.string.delete_original_audio_hint),
            deleteOriginalAudio, enabled = !updatingAudioRetention) { enabled ->
            deleteOriginalAudio = enabled
            updatingAudioRetention = true
            scope.launch {
                try {
                    AmbientChunk.setDeleteAfterTranscription(context, enabled)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    deleteOriginalAudio = AmbientAudioPreferences.deleteAfterTranscription(context)
                    android.widget.Toast.makeText(context, appText(R.string.audio_retention_update_failed), android.widget.Toast.LENGTH_SHORT).show()
                } finally {
                    updatingAudioRetention = false
                }
            }
        }
    }
}

@Composable
private fun AutomaticReminderAccess() {
    val context = LocalContext.current
    val activity = androidx.activity.compose.LocalActivity.current
    var notifications by remember { mutableStateOf(com.locusable.admh.reminders.ReminderManager.notificationsAllowed(context)) }
    var exact by remember { mutableStateOf(com.locusable.admh.reminders.ReminderManager.exactAllowed(context)) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        notifications = com.locusable.admh.reminders.ReminderManager.notificationsAllowed(context)
        exact = com.locusable.admh.reminders.ReminderManager.exactAllowed(context)
    }
    val requestNotifications = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        notifications = com.locusable.admh.reminders.ReminderManager.notificationsAllowed(context)
        openNotificationSettingsAfterDenial(activity, granted)
    }
    com.locusable.admh.reminders.ReminderAccess(notifications, exact, onNotifications = {
        openReminderNotificationAccess(context) {
            requestNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }, onExact = {
        if (android.os.Build.VERSION.SDK_INT >= 31) openPermissionSettings(context,
            android.content.Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                android.net.Uri.parse("package:${context.packageName}")))
    })
}
