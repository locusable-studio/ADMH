package com.locusable.admh.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.locusable.admh.R
import com.locusable.admh.appText

@Composable
internal fun BackgroundPermissionRows(exempt: Boolean) {
    val context = LocalContext.current
    PermissionStatusCard(R.drawable.ic_nav_permission, appText(R.string.battery_optimization_permission),
        appText(R.string.battery_optimization_description), exempt, required = true,
        actionLabel = appText(R.string.open_settings)) {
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
    Toast.makeText(context, appText(R.string.permission_settings_unavailable), Toast.LENGTH_LONG).show()
}
