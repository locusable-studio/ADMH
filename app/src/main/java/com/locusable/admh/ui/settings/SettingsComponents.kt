package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.appText
import com.locusable.admh.speech.*
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.components.AppDialog
import com.locusable.admh.ui.components.AppShapes
import kotlinx.coroutines.launch

@Composable
internal fun AiConfigurationRow(profile: AiProfile, onClick: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var summary by remember(profile) { mutableStateOf(appText(R.string.loading_config)) }
    val settingsRevision by AiSettings.changes.collectAsState()
    LaunchedEffect(profile, settingsRevision) {
        summary = try {
            val config = AiSettings.load(context, profile)
            val state = if (config.verified) appText(R.string.verified) else appText(R.string.unverified)
            if (config.model.isBlank()) state else config.model + " · " + state
        } catch (error: kotlinx.coroutines.CancellationException) { throw error }
        catch (_: Exception) { "" }
    }
    SettingsRow(settingLabel(profile.title), summary, R.drawable.ic_ai, onClick = onClick)
}

@Composable
internal fun SettingsChevron() {
    Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun SettingsNavigationRow(title: String, summary: String, onClick: () -> Unit) {
    SettingsRow(settingLabel(title), summary, onClick = onClick)
}

@Composable
internal fun SettingsDestinationRow(destination: SettingsDestination, onClick: () -> Unit) {
    SettingsRow(appText(destination.title), appText(destination.summary), destination.icon, onClick = onClick)
}

@Composable
internal fun settingsContainerColor() = MaterialTheme.colorScheme.surfaceContainerLow

@Composable
internal fun MicrophonePermissionRow(allowed: Boolean, onPermissionChanged: (Boolean) -> Unit) {
    val context = LocalContext.current
    val activity = androidx.activity.compose.LocalActivity.current
    val permission = android.Manifest.permission.RECORD_AUDIO
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val requestPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        onPermissionChanged(granted)
        showSettings = !granted && activity != null &&
            !androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
    }
    LaunchedEffect(allowed) { if (allowed) showSettings = false }
    PermissionStatusCard(R.drawable.ic_mic, appText(R.string.microphone), appText(R.string.microphone_description), allowed, required = true) {
        requestPermission.launch(permission)
    }
    if (showSettings) AppDialog(
        title = appText(R.string.allow_microphone),
        onDismissRequest = { showSettings = false },
        text = { Text(appText(R.string.microphone_settings)) },
        confirmButton = {
            TextButton(onClick = {
                showSettings = false
                context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:${context.packageName}")))
            }) { Text(appText(R.string.open_settings)) }
        },
        dismissButton = { TextButton(onClick = { showSettings = false }) { Text(appText(R.string.cancel)) } }
    )
}

@Composable
internal fun SettingsPageTitle(title: String, onBack: (() -> Unit)? = LocalPageBack.current, highlightVocabulary: Boolean = false, actions: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) { AppIcon(R.drawable.ic_back, appText(R.string.back)) }
        }
        Text(
                if (highlightVocabulary) com.locusable.admh.ui.components.searchHighlight(title)
                else androidx.compose.ui.text.AnnotatedString(title),
                Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.headlineSmall, maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        actions?.invoke()
    }
}

@Composable
internal fun AboutSettingsPage(contentPadding: PaddingValues, onCheckUpdate: (() -> Unit)? = null, onBack: (() -> Unit)? = LocalPageBack.current) {
    val context = LocalContext.current
    val info = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0) }
    val build = appText(R.string.build_number, info.longVersionCode)
    val versionDetails = listOfNotNull(info.versionName, build).joinToString(" · ")
    SettingsPage(appText(R.string.about), contentPadding, onBack = onBack) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                painterResource(R.drawable.ic_admh), contentDescription = null,
                modifier = Modifier.size(44.dp), tint = MaterialTheme.colorScheme.onSurface,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(appText(R.string.app_name), style = MaterialTheme.typography.titleMedium)
                com.locusable.admh.ui.components.AppSupportingText(appText(R.string.about_tagline))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    com.locusable.admh.ui.components.AppSupportingText(appText(R.string.version))
                    com.locusable.admh.ui.components.AppSupportingText(versionDetails)
                }
            }
        }
        if (onCheckUpdate != null) CheckForUpdateButton(onClick = onCheckUpdate)
        SettingsGroup { LanguageSetting() }
    }
}

@Composable
private fun CheckForUpdateButton(onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        shape = AppShapes.container,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Text(appText(R.string.update_check))
    }
}
