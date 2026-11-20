package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.appText
import com.locusable.admh.speech.*
import com.locusable.admh.ui.common.AppIcon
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
    if (showSettings) AlertDialog(
        onDismissRequest = { showSettings = false },
        title = { Text(appText(R.string.allow_microphone)) },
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
internal fun AboutSettingsPage(contentPadding: PaddingValues, onBack: (() -> Unit)? = LocalPageBack.current) {
    val context = LocalContext.current
    val info = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0) }
    SettingsPage(settingLabel("关于"), contentPadding, onBack = onBack) {

        Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Surface(shape = androidx.compose.foundation.shape.CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                Icon(painterResource(R.drawable.ic_launcher_monochrome), null, Modifier.size(104.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Text(appText(R.string.app_name), Modifier.padding(top = 16.dp).semantics { heading() }, style = MaterialTheme.typography.headlineMedium,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            Text(appText(R.string.about_tagline), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(24.dp))
        SettingsGroup {
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(4.dp),
                colors = CardDefaults.cardColors(containerColor = settingsContainerColor())) {
                Column(Modifier.padding(20.dp)) {
                    Text(appText(R.string.version), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(info.versionName ?: "—", style = MaterialTheme.typography.displaySmall, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text(appText(R.string.build_number, info.longVersionCode), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            LanguageSetting()
        }
    }
}
