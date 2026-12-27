package com.locusable.admh.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.ui.components.AppPrimaryButton
import com.locusable.admh.ui.components.LocalCompactIme
import com.locusable.admh.ui.components.AppPanel
import com.locusable.admh.ui.components.AppStepIndicator
import com.locusable.admh.ui.components.AppSupportingText

@Composable
internal fun AiSetupGate(storageAvailable: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context, storageAvailable) {
        if (storageAvailable) com.locusable.admh.data.settings.StoragePreferences.get(context, "onboarding") else null
    }
    var complete by remember(preferences) { mutableStateOf(preferences?.getBoolean("memory_setup_complete", false) == true) }
    if (complete) content() else AiSetupScreen(storageAvailable) {
        context.saveSetting {
            checkNotNull(preferences).edit().putBoolean("memory_setup_complete", true).apply()
            complete = true
        }
    }
}

@Composable
internal fun AiSetupScreen(storageAvailable: Boolean = true, onFinish: () -> Unit) {
    var savedStep by rememberSaveable { mutableIntStateOf(0) }
    val permissions = rememberCapturePermissions()
    val step = if (savedStep > 1 && (!storageAvailable || !permissions.ready)) 1 else savedStep
    SetupPage(step, storageAvailable && permissions.ready, { savedStep = it }, onFinish)
}

@Composable
internal fun SetupPage(step: Int, permissionsReady: Boolean, navigate: (Int) -> Unit, onFinish: () -> Unit) {
    val titles = listOf(R.string.j_welcome_title, R.string.j_configure, R.string.j_download, R.string.j_connect)
    val back: () -> Unit = { navigate(step - 1) }
    BackHandler(enabled = step > 0, onBack = back)
    SettingsScaffold(onBack = back.takeIf { step > 0 }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            SettingsPageTitle(appText(titles[step]))
            if (!LocalCompactIme.current) AppStepIndicator(step, titles.size, Modifier.padding(bottom = 12.dp))
            key(step) {
                val body = Modifier.fillMaxWidth().weight(1f)
                    .padding(bottom = if (LocalCompactIme.current) 0.dp else 12.dp)
                    .verticalScroll(rememberScrollState())
                when (step) {
                    0 -> {
                        Column(body, verticalArrangement = Arrangement.Center) { WelcomeContent() }
                        AppPrimaryButton(appText(R.string.j_start)) { navigate(1) }
                    }
                    1 -> {
                        Column(body.padding(vertical = 4.dp)) { SetupPermissionsPage() }
                        AppPrimaryButton(appText(R.string.next), enabled = permissionsReady) { navigate(2) }
                    }
                    2 -> {
                        val context = LocalContext.current
                        val speech = remember(context) { SpeechModelStore.get(context) }
                        val state by speech.state.collectAsState()
                        Column(body.padding(vertical = 4.dp)) {
                            SettingsLabel(appText(R.string.j_devices), Modifier.padding(start = 4.dp, top = 6.dp, bottom = 8.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                LocalModelSurface { ModelDownloadCard(speech) }
                                SpeakerModelCard()
                                EmbeddingModelCard()
                            }
                        }
                        AppPrimaryButton(appText(R.string.next), enabled = state == ModelState.Ready) { navigate(3) }
                    }
                    3 -> {
                        val editor = rememberAiEditor()
                        Column(body) {
                            AiSettingsCard()
                            if (!editor.loading && !editor.verified && editor.action == null) {
                                AppSupportingText(appText(R.string.j_setup_later), Modifier.padding(top = 8.dp))
                            }
                        }
                        if (!LocalCompactIme.current) AppPrimaryButton(appText(R.string.finish_setup),
                            enabled = !editor.loading && editor.action == null, onClick = onFinish)
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomeContent() {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        AppMark()
        Text(appText(R.string.app_name), Modifier.padding(top = 14.dp, bottom = 4.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineMedium)
        Text(appText(R.string.j_welcome), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
            color = colors.onSurfaceVariant)
    }
    AppPanel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(painterResource(R.drawable.ic_nav_permission), null, Modifier.size(18.dp), tint = colors.primary)
            Text(appText(R.string.j_before), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
        }
        Text(appText(R.string.j_privacy), Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
}
