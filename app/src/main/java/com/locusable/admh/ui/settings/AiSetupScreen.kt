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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.ui.components.AppPrimaryButton
import com.locusable.admh.ui.components.LocalCompactIme
import com.locusable.admh.ui.components.AppShapes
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
    val narrow = compactSettingsWindow()
    SettingsScaffold(onBack = back.takeIf { step > 0 }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            SettingsPageTitle(appText(titles[step]), secondary = step == 0)
            key(step) {
                val body = Modifier.fillMaxWidth().weight(1f)
                    .padding(bottom = if (LocalCompactIme.current) 0.dp else 12.dp)
                    .verticalScroll(rememberScrollState())
                when (step) {
                    0 -> {
                        Column(body, verticalArrangement = Arrangement.Center) { WelcomeContent(narrow) }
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
                            SettingsLabel(appText(R.string.j_devices), Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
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
private fun WelcomeContent(narrow: Boolean) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        androidx.compose.foundation.Image(painterResource(R.drawable.ic_launcher_foreground), null,
            Modifier.size(76.dp).scale(2.15f))
        Text(appText(R.string.app_name), Modifier.padding(top = 12.dp, bottom = 4.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineMedium, fontSize = if (narrow) 26.sp else 28.sp)
        Text(appText(R.string.j_welcome), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
            color = colors.onSurfaceVariant)
    }
    SettingsLabel(appText(R.string.j_before), Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp))
    Surface(Modifier.fillMaxWidth(), shape = AppShapes.container,
        color = settingsContainerColor(), contentColor = colors.onSurface) {
        Text(appText(R.string.j_privacy), Modifier.padding(horizontal = 16.dp, vertical = 15.dp),
            style = MaterialTheme.typography.bodyMedium)
    }
}
