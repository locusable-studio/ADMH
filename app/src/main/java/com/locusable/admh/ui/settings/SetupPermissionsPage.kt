package com.locusable.admh.ui.settings

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.capture.MemoryCapturePermissions
import com.locusable.admh.reminders.ReminderManager

@Composable
internal fun SetupPermissionsPage() {
    val context = LocalContext.current
    val activity = androidx.activity.compose.LocalActivity.current
    val required = rememberCapturePermissions()
    var notificationsAllowed by remember { mutableStateOf(ReminderManager.notificationsAllowed(context)) }
    var exactAllowed by remember { mutableStateOf(ReminderManager.exactAllowed(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notificationsAllowed = ReminderManager.notificationsAllowed(context)
        exactAllowed = ReminderManager.exactAllowed(context)
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notificationsAllowed = ReminderManager.notificationsAllowed(context)
        openNotificationSettingsAfterDenial(activity, granted)
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (required.ready) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val accent = MaterialTheme.colorScheme.primary
                Icon(painterResource(R.drawable.ic_granted), null, Modifier.size(20.dp), tint = accent)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(appText(R.string.ready), style = MaterialTheme.typography.titleSmall, color = accent)
                    Text(appText(R.string.permissions_ready), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        SettingsGroup {
            PermissionStatusCard(R.drawable.ic_nav_permission, appText(R.string.storage_access_title),
                appText(R.string.storage_access_description), required.storage, required = true) {
                openPermissionSettings(context,
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")),
                    Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
            MicrophonePermissionRow(required.microphone) { MemoryCapturePermissions.refresh(context) }
            BackgroundPermissionRows(required.battery)
            PermissionStatusCard(R.drawable.ic_reminder, appText(R.string.notification_permission),
                appText(R.string.notification_description), notificationsAllowed) {
                openReminderNotificationAccess(context) {
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            if (Build.VERSION.SDK_INT >= 31) PermissionStatusCard(R.drawable.ic_reminder,
                appText(R.string.exact_permission), appText(R.string.exact_description), exactAllowed) {
                openPermissionSettings(context, Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.parse("package:${context.packageName}")))
            }
        }
    }
}
