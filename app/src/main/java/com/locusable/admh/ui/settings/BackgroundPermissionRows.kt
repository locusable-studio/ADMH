package com.locusable.admh.ui.settings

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
internal fun rememberBatteryExemption(): Boolean {
    val context = LocalContext.current
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    var exempt by remember(context) { mutableStateOf(power.isIgnoringBatteryOptimizations(context.packageName)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        exempt = power.isIgnoringBatteryOptimizations(context.packageName)
    }
    return exempt
}

@Composable
internal fun BackgroundPermissionRows() {
    val context = LocalContext.current
    val exempt = rememberBatteryExemption()
    PermissionStatusCard(R.drawable.ic_nav_permission, appText(R.string.battery_optimization_permission),
        appText(R.string.battery_optimization_description), exempt, required = true,
        actionLabel = appText(R.string.open_settings)) {
        val action = if (exempt) "android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL"
            else Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
        openBackgroundSettings(context, Intent(action, Uri.parse("package:${context.packageName}")))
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
