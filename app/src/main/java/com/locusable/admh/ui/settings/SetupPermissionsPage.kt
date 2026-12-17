package com.locusable.admh.ui.settings

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.capture.MemoryCapturePermissions

@Composable
internal fun SetupPermissionsPage() {
    val context = LocalContext.current
    val activity = androidx.activity.compose.LocalActivity.current
    val required = rememberCapturePermissions()
    var notificationsAllowed by remember { mutableStateOf(androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notificationsAllowed = androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notificationsAllowed = androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
        openNotificationSettingsAfterDenial(activity, granted)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsGroup(appText(R.string.j_required)) {
            MicrophonePermissionRow(required.microphone) { MemoryCapturePermissions.refresh(context) }
            OptionSwitch(appText(R.string.storage_access_title), appText(R.string.storage_access_description), required.storage) {
                openPermissionSettings(context,
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")),
                    Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
            BackgroundPermissionRows(required.battery)
        }
        SettingsGroup(appText(R.string.permission_optional)) {
            OptionSwitch(appText(R.string.notification_permission), "", notificationsAllowed) {
                openNotificationAccess(context) { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
            }
        }
    }
}
