package com.locusable.admh.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.appText
import com.locusable.admh.speaker.SpeakerModelState
import com.locusable.admh.speaker.SpeakerModelStore
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.symbols.EmbeddingModelState
import com.locusable.admh.symbols.EmbeddingModelStore
import kotlinx.coroutines.CancellationException

@Composable
internal fun AiSetupGate(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { com.locusable.admh.data.settings.StoragePreferences.get(context, "onboarding") }
    var complete by remember { mutableStateOf(preferences.getBoolean("memory_setup_complete", false)) }
    if (complete) content() else AiSetupScreen {
        preferences.edit().putBoolean("memory_setup_complete", true).apply()
        complete = true
    }
}

@Composable
internal fun AiSetupScreen(storageAvailable: Boolean = true, onFinish: () -> Unit) {
    val context = LocalContext.current
    var savedStep by rememberSaveable { mutableIntStateOf(0) }
    val permissions = rememberCapturePermissions()
    val step = if (storageAvailable && permissions.ready) savedStep else 0
    val titles = listOf(R.string.permissions, R.string.speech_model, R.string.embedding_model,
        R.string.speaker_model, R.string.general_model)
    val speech = if (step > 0) remember(context) { SpeechModelStore.get(context) } else null
    val speechState = speech?.state?.collectAsState()?.value
    val embeddingState = if (step >= 2) EmbeddingModelStore.get(context).state.collectAsState().value else null
    val speakerState = if (step >= 3) SpeakerModelStore.get(context).state.collectAsState().value else null
    val modelsReady = speechState == ModelState.Ready && embeddingState == EmbeddingModelState.Ready &&
        speakerState == SpeakerModelState.Ready
    var aiReady by remember { mutableStateOf(false) }
    if (step == 4) {
        val revision by AiSettings.changes.collectAsState()
        LaunchedEffect(revision) {
            aiReady = try { AiSettings.ready(context) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { false }
        }
    }
    BackHandler { if (step > 0) savedStep = step - 1 }
    MaterialTheme {
        SettingsScaffold(onBack = if (step > 0) ({ savedStep = step - 1 }) else null) { padding ->
            SettingsPage(appText(titles[step]), padding, scroll = key(step) { rememberScrollState() }) {
                    Text(appText(R.string.setup_step, step + 1, titles.size),
                        Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    when (step) {
                        0 -> SetupPermissionsPage()
                        1 -> {
                            Surface(shape = com.locusable.admh.ui.components.AppShapes.container, color = settingsContainerColor()) {
                                Column(Modifier.padding(16.dp)) { ModelDownloadCard(checkNotNull(speech), standalone = true) }
                            }
                        }
                        2 -> EmbeddingModelCard()
                        3 -> SpeakerModelCard()
                        4 -> AiSettingsCard(AiProfile.GENERAL, showAction = false)
                    }
                    when (step) {
                        4 -> AiSettingsAction(continueLabel = appText(R.string.finish_setup),
                            onContinue = if (permissions.ready && aiReady && modelsReady) onFinish else null)
                        else -> com.locusable.admh.ui.components.AppPrimaryButton(
                            text = appText(R.string.next),
                            enabled = when (step) {
                                0 -> storageAvailable && permissions.ready
                                1 -> speechState == ModelState.Ready
                                2 -> embeddingState == EmbeddingModelState.Ready
                                else -> speakerState == SpeakerModelState.Ready
                            },
                            onClick = { savedStep = step + 1 })
                    }

            }
        }
    }
}
