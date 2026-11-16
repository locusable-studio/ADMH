package com.locusable.admh.ui.settings

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.locusable.admh.R
import com.locusable.admh.appText

@Composable
internal fun BackgroundPermissionRows() {
    val context = LocalContext.current
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    val activity = remember(context) { context.getSystemService(ActivityManager::class.java) }
    var powerSaving by remember { mutableStateOf(power.isPowerSaveMode) }
    var exempt by remember { mutableStateOf(power.isIgnoringBatteryOptimizations(context.packageName)) }
    var restricted by remember { mutableStateOf(activity.isBackgroundRestricted) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        powerSaving = power.isPowerSaveMode
        exempt = power.isIgnoringBatteryOptimizations(context.packageName)
        restricted = activity.isBackgroundRestricted
    }
    PermissionStatusCard(R.drawable.ic_nav_permission, appText(R.string.battery_saver_permission),
        appText(R.string.battery_saver_description), !powerSaving, actionLabel = appText(R.string.open_settings)) {
        openBackgroundSettings(context, Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))
    }
    PermissionStatusCard(R.drawable.ic_nav_permission, appText(R.string.battery_optimization_permission),
        appText(R.string.battery_optimization_description), exempt, actionLabel = appText(R.string.open_settings)) {
        openBackgroundSettings(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }
    PermissionStatusCard(R.drawable.ic_nav_permission, appText(R.string.background_launch_permission),
        appText(if (restricted) R.string.background_launch_restricted else R.string.background_launch_description), null,
        actionLabel = appText(R.string.open_settings)) {
        openBackgroundSettings(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
    }
}

private fun openBackgroundSettings(context: Context, preferred: Intent) {
    val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
    for (intent in listOf(preferred, fallback, Intent(Settings.ACTION_SETTINGS))) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: android.content.ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
    }
    Toast.makeText(context, appText(R.string.permission_settings_unavailable), Toast.LENGTH_LONG).show()
}
