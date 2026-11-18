package com.locusable.admh.ui.settings

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.reminders.ReminderManager

@Composable
internal fun SetupPermissionsPage(microphoneAllowed: Boolean, onMicrophoneAllowed: (Boolean) -> Unit) {
    val context = LocalContext.current
    var storageAllowed by remember { mutableStateOf(com.locusable.admh.data.AppStorage.available()) }
    var notificationsAllowed by remember { mutableStateOf(ReminderManager.notificationsAllowed(context)) }
    var exactAllowed by remember { mutableStateOf(ReminderManager.exactAllowed(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        storageAllowed = com.locusable.admh.data.AppStorage.available()
        notificationsAllowed = ReminderManager.notificationsAllowed(context)
        exactAllowed = ReminderManager.exactAllowed(context)
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsAllowed = ReminderManager.notificationsAllowed(context)
    }
    SettingsGroup {
        PermissionStatusCard(R.drawable.ic_reminder, appText(R.string.storage_access_title),
            appText(R.string.storage_access_description), storageAllowed, required = true) {
            try { context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}"))) }
            catch (_: android.content.ActivityNotFoundException) {
                context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        }
        MicrophonePermissionRow(microphoneAllowed, onMicrophoneAllowed)
        PermissionStatusCard(R.drawable.ic_reminder, appText(R.string.notification_permission),
            appText(R.string.notification_description), notificationsAllowed) {
            if (Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }
        if (Build.VERSION.SDK_INT >= 31) PermissionStatusCard(R.drawable.ic_reminder,
            appText(R.string.exact_permission), appText(R.string.exact_description), exactAllowed) {
            context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                Uri.parse("package:${context.packageName}")))
        }
        BackgroundPermissionRows()
    }
}
