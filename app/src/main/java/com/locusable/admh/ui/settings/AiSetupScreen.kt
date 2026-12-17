package com.locusable.admh.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.ui.components.AppPrimaryButton
import com.locusable.admh.ui.components.AppShapes
import com.locusable.admh.ui.components.Caption
import com.locusable.admh.ui.components.AppDialog
import com.locusable.admh.ui.components.AppSupportingText

internal val LocalSetupError = staticCompositionLocalOf<((String) -> Unit)?> { null }

@Composable
internal fun AiSetupGate(storageAvailable: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context, storageAvailable) {
        if (storageAvailable) com.locusable.admh.data.settings.StoragePreferences.get(context, "onboarding") else null
    }
    var complete by remember { mutableStateOf(preferences?.getBoolean("memory_setup_complete", false) == true) }
    if (complete) content() else AiSetupScreen(storageAvailable) {
        checkNotNull(preferences).edit().putBoolean("memory_setup_complete", true).apply()
        complete = true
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
    val narrow = LocalConfiguration.current.screenWidthDp <= 370
    SettingsScaffold(onBack = back.takeIf { step > 0 }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            SettingsPageTitle(appText(titles[step]))
            key(step) {
                val body = Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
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
                        var error by remember { mutableStateOf<String?>(null) }
                        CompositionLocalProvider(LocalSetupError provides { message -> error = message }) {
                            Column(body.padding(vertical = 4.dp)) {
                                Caption(appText(R.string.j_devices))
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    LocalModelSurface { ModelDownloadCard(speech) }
                                    SpeakerModelCard()
                                    EmbeddingModelCard()
                                }
                            }
                        }
                        error?.let { message ->
                            AppDialog(appText(R.string.j_model_error), { error = null },
                                text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
                                confirmButton = { TextButton({ error = null }) { Text(appText(R.string.close_capsules)) } })
                        }
                        AppPrimaryButton(appText(R.string.next), enabled = state == ModelState.Ready) { navigate(3) }
                    }
                    3 -> {
                        val editor = rememberAiEditor()
                        Column(body.padding(bottom = 12.dp)) {
                            AiSettingsCard()
                            if (!editor.loading && !editor.verified && editor.action == null) {
                                AppSupportingText(appText(R.string.j_setup_later), Modifier.padding(top = 8.dp))
                            }
                        }
                        AppPrimaryButton(appText(R.string.finish_setup),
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
    Text(appText(R.string.app_name), Modifier.padding(vertical = 8.dp),
        style = MaterialTheme.typography.headlineMedium, fontSize = if (narrow) 24.sp else 28.sp)
    Text(appText(R.string.j_welcome), Modifier.padding(bottom = 6.dp),
        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    Caption(appText(R.string.j_before))
    Surface(Modifier.fillMaxWidth().padding(vertical = 6.dp), shape = AppShapes.container,
        color = settingsContainerColor(), contentColor = colors.onSurface) {
        Text(appText(R.string.j_privacy), Modifier.padding(horizontal = 16.dp, vertical = 15.dp),
            style = MaterialTheme.typography.bodyMedium)
    }
}
