package com.locusable.cuip.ai

import com.locusable.cuip.appText
import com.locusable.cuip.R
import com.locusable.cuip.MicrophonePermissionRow
import com.locusable.cuip.PermissionStatusCard
import com.locusable.cuip.rememberMicrophoneAllowed

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

@Composable
internal fun AiSetupGate(
    notificationsAllowed: Boolean, exactAllowed: Boolean, assistantEnabled: Boolean,
    onNotifications: () -> Unit, onExactAlarm: () -> Unit, onSetAssistant: () -> Unit,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("onboarding", android.content.Context.MODE_PRIVATE) }
    var complete by rememberSaveable { mutableStateOf(preferences.getBoolean("required_setup_complete", false)) }
    if (complete) content() else AiSetupScreen(
        notificationsAllowed, exactAllowed, assistantEnabled, onNotifications, onExactAlarm, onSetAssistant
    ) {
        preferences.edit().putBoolean("required_setup_complete", true).apply()
        complete = true
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AiSetupScreen(
    notificationsAllowed: Boolean = false, exactAllowed: Boolean = false, assistantEnabled: Boolean = false,
    onNotifications: () -> Unit = {}, onExactAlarm: () -> Unit = {}, onSetAssistant: () -> Unit = {},
    onFinish: () -> Unit
) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    val profile = AiProfile.entries.getOrNull(step)
    var microphoneAllowed by rememberMicrophoneAllowed()
    val permissionsReady = microphoneAllowed && notificationsAllowed &&
        (android.os.Build.VERSION.SDK_INT < 31 || exactAllowed) && assistantEnabled
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val steps = AiProfile.entries.size + 1
    fun finish() { focus.clearFocus(); onFinish() }
    fun previous() { focus.clearFocus(); step-- }
    val revision by AiSettings.changes.collectAsState()
    var verified by remember(step) { mutableStateOf(false) }
    LaunchedEffect(step, revision) {
        verified = try {
            val config = profile?.let { AiSettings.load(context, it) }
            if (profile == null) AiSettings.ready(context) else config != null && config.verified && runCatching { config.validate(checkNotNull(profile)) }.isSuccess &&
                (step == 0 || AiSettings.ready(context))
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { false }
    }
    BackHandler { if (step > 0) previous() }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            TopAppBar(
                title = { Text(if (profile == null) com.locusable.cuip.settingLabel("权限") else appText(R.string.models), style = MaterialTheme.typography.titleLarge) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer))
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding), contentAlignment = Alignment.TopCenter) {
            val scroll = key(profile) { rememberScrollState() }
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().imePadding()
                .verticalScroll(scroll).padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(appText(R.string.setup_step, step + 1, steps), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth().semantics { contentDescription = appText(R.string.setup_step, step + 1, steps) },
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        repeat(steps) { index ->
                            Surface(Modifier.weight(1f).height(4.dp), shape = RoundedCornerShape(2.dp),
                                color = if (index <= step) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant) {}
                        }
                    }
                }
                if (profile != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(com.locusable.cuip.settingLabel(profile.title), style = MaterialTheme.typography.headlineMedium)
                        Text(appText(if (profile == AiProfile.GENERAL) R.string.general_setup else R.string.decision_setup),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    key(profile) {
                        AiSettingsCard(profile, continueLabel = appText(R.string.next),
                            onContinue = if (verified) ({ focus.clearFocus(); step++ }) else null)
                    }
                } else {
                    Text(com.locusable.cuip.settingLabel("权限"), style = MaterialTheme.typography.headlineMedium)
                    MicrophonePermissionRow(microphoneAllowed) { microphoneAllowed = it }
                    PermissionStatusCard(R.drawable.ic_reminder, appText(R.string.notification_permission),
                        appText(R.string.notification_description), notificationsAllowed, onNotifications)
                    if (android.os.Build.VERSION.SDK_INT >= 31)
                        PermissionStatusCard(R.drawable.ic_reminder, appText(R.string.exact_permission),
                            appText(R.string.exact_description), exactAllowed, onExactAlarm)
                    PermissionStatusCard(R.drawable.ic_mic, appText(R.string.assistant_permission),
                        appText(R.string.assistant_description), assistantEnabled, onSetAssistant)
                    Button(onClick = { finish() }, enabled = permissionsReady && verified,
                        modifier = Modifier.fillMaxWidth()) { Text(appText(R.string.finish_setup)) }
                }
            }
        }
    }
}
