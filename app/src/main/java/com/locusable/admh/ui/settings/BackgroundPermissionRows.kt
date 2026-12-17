package com.locusable.admh.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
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

internal fun openNotificationAccess(context: Context, requestPermission: (() -> Unit)? = null) {
    if (requestPermission != null && android.os.Build.VERSION.SDK_INT >= 33 &&
        androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) !=
        android.content.pm.PackageManager.PERMISSION_GRANTED
    ) {
        requestPermission()
        return
    }

    val appSettings = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    openPermissionSettings(context, appSettings)
}

internal fun openNotificationSettingsAfterDenial(activity: android.app.Activity?, granted: Boolean) {
    if (!granted && activity != null && !androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(
            activity, android.Manifest.permission.POST_NOTIFICATIONS,
        )
    ) {
        openNotificationAccess(activity)
    }
}
