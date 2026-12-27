package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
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
import com.locusable.admh.ui.components.LocalCompactIme
import com.locusable.admh.ui.theme.panel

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
    SettingsRow(settingLabel(profile.title), summary, R.drawable.ic_cloud, onClick = onClick)
}

@Composable
internal fun SettingsChevron() {
    Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun SettingsDestinations(title: Int, vararg destinations: SettingsDestination, onPage: (String) -> Unit) {
    SettingsGroup(appText(title)) {
        destinations.forEachIndexed { index, destination ->
            if (index > 0) SettingsDivider(afterIcon = true)
            SettingsRow(appText(destination.title), destination.summary?.let { appText(it) }, destination.icon) {
                onPage(destination.route)
            }
        }
    }
}

@Composable
internal fun settingsContainerColor() = MaterialTheme.colorScheme.panel

@Composable
internal fun MicrophonePermissionRow(allowed: Boolean, onPermissionChanged: (Boolean) -> Unit) {
    val context = LocalContext.current
    val request = rememberPermissionRequest(android.Manifest.permission.RECORD_AUDIO, allowed,
        R.string.allow_microphone, R.string.microphone_settings, { openPermissionSettings(context) },
        onPermissionChanged = onPermissionChanged)
    OptionSwitch(appText(R.string.microphone), appText(R.string.microphone_description), allowed) {
        if (allowed) openPermissionSettings(context) else request()
    }
}

@Composable
internal fun rememberPermissionRequest(
    permission: String, allowed: Boolean, title: Int, settingsHint: Int,
    openSettings: () -> Unit, optionalPermission: String? = null, onPermissionChanged: (Boolean) -> Unit,
): () -> Unit {
    val activity = androidx.activity.compose.LocalActivity.current
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val requestPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[permission] == true
        onPermissionChanged(granted)
        showSettings = !granted && activity != null &&
            !androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
    }
    LaunchedEffect(allowed) { if (allowed) showSettings = false }
    if (showSettings) AppDialog(
        title = appText(title),
        onDismissRequest = { showSettings = false },
        text = { SettingsDialogText(appText(settingsHint)) },
        confirmButton = {
            TextButton(onClick = {
                showSettings = false
                openSettings()
            }) { Text(appText(R.string.open_settings)) }
        },
        dismissButton = { TextButton(onClick = { showSettings = false }) { Text(appText(R.string.cancel)) } }
    )
    return { requestPermission.launch(listOfNotNull(permission, optionalPermission).toTypedArray()) }
}

@Composable
internal fun SettingsDialogText(message: String) {
    Text(message, Modifier.verticalScroll(rememberScrollState()))
}

@Composable
internal fun SettingsPageTitle(
    title: String, onBack: (() -> Unit)? = LocalPageBack.current,
    secondary: Boolean = false, actions: (@Composable () -> Unit)? = null,
) {
    if (LocalCompactIme.current) return
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) { AppIcon(R.drawable.ic_back, appText(R.string.back)) }
        }
        Text(title, Modifier.weight(1f).then(if (secondary) Modifier else Modifier.semantics { heading() }),
            style = when {
                secondary -> MaterialTheme.typography.titleMedium
                onBack == null -> MaterialTheme.typography.headlineLarge
                else -> MaterialTheme.typography.headlineSmall
            },
            color = if (secondary) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        if (actions != null) {
            Row(if (secondary) Modifier.weight(1f).wrapContentWidth(Alignment.End) else Modifier,
                verticalAlignment = Alignment.CenterVertically) { actions() }
        }
    }
}

@Composable
internal fun AppMark() {
    Surface(shape = RoundedCornerShape(24.dp), color = colorResource(R.color.ic_launcher_background),
        modifier = Modifier.size(92.dp)) {
        Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.requiredSize(150.dp))
    }
}

@Composable
internal fun AboutSettingsPage(contentPadding: PaddingValues, onCheckUpdate: (() -> Unit)? = null, onBack: (() -> Unit)? = LocalPageBack.current) {
    val context = LocalContext.current
    val info = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0) }
    val build = appText(R.string.build_number, info.longVersionCode)
    val versionDetails = listOfNotNull(info.versionName, build).joinToString(" · ")
    SettingsPage(appText(R.string.about), contentPadding, onBack = onBack) {
        val colors = MaterialTheme.colorScheme
        Column(Modifier.fillMaxWidth().padding(top = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            AppMark()
            Spacer(Modifier.height(14.dp))
            Text(appText(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
            Text("All-Day-Memory Harness", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Text(versionDetails, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            if (onCheckUpdate != null) {
                Spacer(Modifier.height(24.dp))
                FilledTonalButton(onClick = onCheckUpdate, modifier = Modifier.heightIn(min = 48.dp), elevation = null,
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp)) {
                    Icon(painterResource(R.drawable.ic_refresh), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(appText(R.string.update_check))
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 24.dp), color = colors.outlineVariant)
            Text("Apache License 2.0", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            Text(androidx.compose.ui.text.buildAnnotatedString {
                append("© OpenStreetMap contributors · ODbL")
                addLink(androidx.compose.ui.text.LinkAnnotation.Url("https://www.openstreetmap.org/copyright"), 0, length)
            }, modifier = Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.bodySmall,
                color = colors.primary)
        }
    }
}
