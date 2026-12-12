package com.locusable.admh.ui.settings

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.components.AppDialog
import com.locusable.admh.update.APK_MIME_TYPE
import com.locusable.admh.update.AppUpdateCoordinator
import com.locusable.admh.update.UpdateStatus
import kotlinx.coroutines.awaitCancellation
import java.io.File
import java.io.IOException

@Composable
internal fun AppUpdateHost(activity: Activity, lifecycle: Lifecycle, model: AppUpdateCoordinator, blockedByDialog: Boolean = false) {
    val status by model.status.collectAsState()
    val host by model.host.collectAsState()
    val token = remember { Any() }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val ownsUi = host === token && !blockedByDialog
    var showing by remember { mutableStateOf(false) }
    var pendingApk by rememberSaveable { mutableStateOf<String?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        pendingApk?.let { model.permissionResult(it, activity.packageManager.canRequestPackageInstalls()) }
        pendingApk = null
    }
    DisposableEffect(activity, model) {
        onDispose {
            if (activity.isFinishing && pendingApk != null && model.status.value == UpdateStatus.Authorizing) model.dismiss()
        }
    }
    LaunchedEffect(lifecycle, model) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            model.resumeHost(token, focused = activity.hasWindowFocus(), waitingForPermission = pendingApk != null)
            try { awaitCancellation() } finally { model.pauseHost(token) }
        }
    }
    LaunchedEffect(windowFocused) {
        if (windowFocused) model.focusHost(token)
    }
    LaunchedEffect(ownsUi, windowFocused, status != null) {
        if (!ownsUi || status == null) showing = false
        else if (windowFocused) showing = true
    }
    LaunchedEffect(status, ownsUi, windowFocused) {
        val install = status as? UpdateStatus.Install ?: return@LaunchedEffect
        if (!ownsUi || !windowFocused || model.host.value !== token || model.status.value != install) return@LaunchedEffect
        val apk = try { model.installFile(install.apk) } catch (_: IOException) { null }
        when {
            apk == null -> model.notice(R.string.update_apk_missing)
            !activity.packageManager.canRequestPackageInstalls() -> model.permissionRequired(install.apk)
            activity.openPackageInstaller(apk) -> model.dismiss()
            else -> model.notice(R.string.update_installer_unavailable)
        }
    }
    if (ownsUi && showing) AppUpdateDialog(status, model::accept, model::dismiss) { apk ->
        if (!model.openPermissionSettings(apk)) return@AppUpdateDialog
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", activity.packageName, null))
        pendingApk = apk
        try {
            permission.launch(intent)
        } catch (_: ActivityNotFoundException) {
            pendingApk = null
            model.notice(R.string.update_installer_unavailable)
        } catch (_: SecurityException) {
            pendingApk = null
            model.notice(R.string.update_installer_unavailable)
        }
    }
}

@Composable
internal fun AppUpdateDialog(
    status: UpdateStatus?,
    onAccept: (UpdateStatus.Available) -> Unit,
    onDismiss: () -> Unit,
    onOpenPermissionSettings: (String) -> Unit,
) {
    val title: Int
    val message: Int?
    val action: Int?
    val confirm: () -> Unit
    when (status) {
        null, UpdateStatus.Authorizing, is UpdateStatus.Install -> return
        UpdateStatus.Verifying -> {
            title = R.string.update_install
            message = R.string.update_verifying
            action = null
            confirm = onDismiss
        }
        UpdateStatus.Checking -> {
            title = R.string.update_checking
            message = null
            action = null
            confirm = onDismiss
        }
        is UpdateStatus.Available -> {
            title = R.string.update_available
            message = null
            action = if (status.cached) R.string.update_install else R.string.update_download
            confirm = { onAccept(status) }
        }
        is UpdateStatus.Downloading -> {
            title = R.string.update_downloading
            message = null
            action = null
            confirm = onDismiss
        }
        is UpdateStatus.Permission -> {
            title = R.string.update_install
            message = if (status.denied) R.string.update_install_not_allowed else R.string.update_allow_install
            action = R.string.update_open_settings
            confirm = { onOpenPermissionSettings(status.apk) }
        }
        is UpdateStatus.Notice -> {
            title = R.string.update_check
            message = status.message
            action = R.string.close_capsules
            confirm = onDismiss
        }
    }
    AppDialog(
        title = appText(title),
        onDismissRequest = onDismiss,
        modifier = Modifier.fillMaxWidth().testTag("update_dialog"),
        text = {
            Box(Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                when (status) {
                    UpdateStatus.Checking -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    is UpdateStatus.Available -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(appText(R.string.update_version, status.release.versionName, status.release.versionCode),
                            style = MaterialTheme.typography.titleSmall)
                        val notes = remember(status.release.notes) {
                            status.release.notes.lineSequence().map(String::trimEnd)
                                .filterNot { it.startsWith("# ") || it.startsWith("## ") }
                                .joinToString("\n") { if (it.startsWith("- ")) "• ${it.removePrefix("- ")}" else it }
                                .replace("**", "").trim()
                        }
                        if (notes.isNotEmpty()) Text(notes)
                    }
                    is UpdateStatus.Downloading -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        LinearProgressIndicator(progress = { status.percent / 100f }, modifier = Modifier.fillMaxWidth())
                        Text(if (status.percent == 100) appText(R.string.update_verifying)
                            else appText(R.string.update_percent, status.percent))
                    }
                    else -> if (message != null) Text(appText(message))
                }
            }
        },
        confirmButton = { TextButton(onClick = confirm) { Text(appText(action ?: R.string.cancel)) } },
        dismissButton = if (status is UpdateStatus.Available || status is UpdateStatus.Permission) {
            { TextButton(onClick = onDismiss) { Text(appText(R.string.cancel)) } }
        } else null,
    )
}

@Suppress("DEPRECATION")
private fun Activity.openPackageInstaller(apk: File): Boolean {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(FileProvider.getUriForFile(this, "$packageName.update.apk", apk), APK_MIME_TYPE)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val installer = packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY)
        .firstOrNull()?.activityInfo ?: return false
    intent.component = ComponentName(installer.packageName, installer.name)
    return try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
