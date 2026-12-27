package com.locusable.admh.ui.settings

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.capture.MemoryCapturePermissions

@Composable
internal fun SetupPermissionsPage() {
    val context = LocalContext.current
    val required = rememberCapturePermissions()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsGroup(appText(R.string.j_required)) {
            MicrophonePermissionRow(required.microphone) { MemoryCapturePermissions.refresh(context) }
            SettingsDivider()
            OptionSwitch(appText(R.string.storage_access_title), appText(R.string.storage_access_description), required.storage) {
                openPermissionSettings(context,
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")),
                    Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
            SettingsDivider()
            BackgroundPermissionRows(required.battery)
        }
        SettingsGroup(appText(R.string.permission_optional)) {
            NotificationPermissionRow()
            SettingsDivider()
            LocationPermissionRow()
        }
    }
}
