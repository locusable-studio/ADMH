package com.locusable.admh.ui.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.locusable.admh.R
import com.locusable.admh.appText

@Composable
internal fun BackgroundPermissionRows(exempt: Boolean) {
    val context = LocalContext.current
    OptionSwitch(appText(R.string.battery_optimization_permission),
        appText(R.string.battery_optimization_description), exempt) {
        val action = if (exempt) "android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL"
            else Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
        openPermissionSettings(context, Intent(action, Uri.parse("package:${context.packageName}")))
    }
}

internal fun openPermissionSettings(context: Context, vararg preferred: Intent) {
    val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
    for (intent in preferred.toList() + listOf(fallback, Intent(Settings.ACTION_SETTINGS))) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: android.content.ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
    }
}

@Composable
internal fun NotificationPermissionRow() {
    val context = LocalContext.current
    val manager = remember(context) { NotificationManagerCompat.from(context) }
    var allowed by remember(manager) { mutableStateOf(manager.areNotificationsEnabled()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = manager.areNotificationsEnabled() }
    fun openSettings() {
        openPermissionSettings(context, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }
    val request = if (Build.VERSION.SDK_INT >= 33) {
        rememberPermissionRequest(Manifest.permission.POST_NOTIFICATIONS, allowed,
            R.string.notification_permission, R.string.notification_settings, ::openSettings) {
            allowed = manager.areNotificationsEnabled()
        }
    } else null
    OptionSwitch(appText(R.string.notification_permission), appText(R.string.notification_description), allowed) {
        if (Build.VERSION.SDK_INT >= 33 && request != null &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) request() else openSettings()
    }
}
