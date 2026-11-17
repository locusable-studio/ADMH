package com.locusable.admh.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.appText
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.speaker.SpeakerModelState
import com.locusable.admh.speaker.SpeakerModelStore
import com.locusable.admh.symbols.EmbeddingModelState
import com.locusable.admh.symbols.EmbeddingModelStore
import com.locusable.admh.ui.settings.ModelDownloadCard
import kotlinx.coroutines.CancellationException

@Composable
internal fun AiSetupGate(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("onboarding", android.content.Context.MODE_PRIVATE) }
    var complete by remember { mutableStateOf(preferences.getBoolean("memory_setup_complete", false)) }
    if (complete) content() else AiSetupScreen {
        preferences.edit().putBoolean("memory_setup_complete", true).apply()
        complete = true
    }
}

@Composable
internal fun AiSetupScreen(initialStep: Int = 0, onFinish: () -> Unit) {
    val context = LocalContext.current
    val speech = remember(context) { SpeechModelStore.get(context) }
    val speechState by speech.state.collectAsState()
    val embeddingState by EmbeddingModelStore.get(context).state.collectAsState()
    val speakerState by SpeakerModelStore.get(context).state.collectAsState()
    var step by rememberSaveable { mutableIntStateOf(initialStep.coerceIn(0, 4)) }
    var microphoneAllowed by rememberMicrophoneAllowed()
    val batteryExempt = rememberBatteryExemption()
    val titles = listOf(R.string.speech_model, R.string.embedding_model, R.string.speaker_model,
        R.string.general_model, R.string.permissions)
    val modelsReady = speechState == ModelState.Ready && embeddingState == EmbeddingModelState.Ready &&
        speakerState == SpeakerModelState.Ready
    val revision by AiSettings.changes.collectAsState()
    var aiReady by remember { mutableStateOf(false) }
    LaunchedEffect(revision) {
        aiReady = try { AiSettings.ready(context) }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { false }
    }
    BackHandler { if (step > 0) step-- }
    MaterialTheme {
        SettingsScaffold(bottomBar = if (step > 0) ({
            SettingsBottomBack(appText(titles[step - 1])) { step-- }
        }) else null) { padding ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()
                    .verticalScroll(key(step) { rememberScrollState() }).padding(padding),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SettingsPageTitle(appText(titles[step]))
                    Text(appText(R.string.setup_step, step + 1, titles.size),
                        Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    when (step) {
                        0 -> {
                            Surface(shape = com.locusable.admh.ui.components.AppShapes.container, color = settingsContainerColor()) {
                                Column(Modifier.padding(16.dp)) { ModelDownloadCard(speech, standalone = true) }
                            }
                        }
                        1 -> {
                            EmbeddingModelCard()
                        }
                        2 -> SpeakerModelCard()
                        3 -> AiSettingsCard(AiProfile.GENERAL, showAction = false)
                        4 -> SetupPermissionsPage(microphoneAllowed) { microphoneAllowed = it }
                    }
                    when (step) {
                        3 -> AiSettingsAction(continueLabel = appText(R.string.next),
                            onContinue = if (aiReady && modelsReady) ({ step++ }) else null)
                        else -> com.locusable.admh.ui.components.AppPrimaryButton(
                            text = appText(if (step == 4) R.string.finish_setup else R.string.next),
                            enabled = when (step) {
                                0 -> speechState == ModelState.Ready
                                1 -> embeddingState == EmbeddingModelState.Ready
                                2 -> speakerState == SpeakerModelState.Ready
                                else -> microphoneAllowed && batteryExempt && aiReady && modelsReady
                            },
                            onClick = { if (step == 4) onFinish() else step++ })
                    }

                }
            }
        }
    }
}
