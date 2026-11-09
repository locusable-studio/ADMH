package com.locusable.cuip.ai

import com.locusable.cuip.appText
import com.locusable.cuip.R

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
internal fun AiSetupGate(openSettings: Boolean = false, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("onboarding", android.content.Context.MODE_PRIVATE) }
    var complete by rememberSaveable { mutableStateOf(preferences.getBoolean("ai_setup_seen", false)) }
    if (complete || openSettings) content() else AiSetupScreen {
        preferences.edit().putBoolean("ai_setup_seen", true).apply()
        complete = true
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AiSetupScreen(onFinish: () -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    val profile = AiProfile.entries[step]
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val steps = AiProfile.entries.size
    fun finish() { focus.clearFocus(); onFinish() }
    fun previous() { focus.clearFocus(); step-- }
    val revision by AiSettings.changes.collectAsState()
    var verified by remember(step) { mutableStateOf(false) }
    LaunchedEffect(step, revision) {
        verified = try {
            val config = AiSettings.load(context, profile)
            config.verified && runCatching { config.validate(profile) }.isSuccess &&
                (step == 0 || AiSettings.ready(context))
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { false }
    }
    BackHandler { if (step > 0) previous() else finish() }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            TopAppBar(
                title = { Text(appText(R.string.models), style = MaterialTheme.typography.titleLarge) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                actions = { TextButton(onClick = { finish() }) { Text(appText(R.string.skip)) } })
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
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(com.locusable.cuip.settingLabel(profile.title), style = MaterialTheme.typography.headlineMedium)
                    Text(if (profile == AiProfile.GENERAL) appText(R.string.general_setup) else appText(R.string.decision_setup),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                key(profile) {
                    AiSettingsCard(profile, continueLabel = if (step < steps - 1) appText(R.string.next) else appText(R.string.finish_setup),
                        onContinue = if (verified) ({ focus.clearFocus(); if (step < steps - 1) step++ else finish() }) else null)
                }
                Text(appText(R.string.skip_setup),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
