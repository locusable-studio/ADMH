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
import com.locusable.admh.symbols.EmbeddingModelState
import com.locusable.admh.symbols.EmbeddingModelStore
import com.locusable.admh.ui.assistant.ModelDownloadCard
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
internal fun AiSetupScreen(onFinish: () -> Unit) {
    val context = LocalContext.current
    val speech = remember(context) { SpeechModelStore.get(context) }
    val speechState by speech.state.collectAsState()
    val embeddingState by EmbeddingModelStore.get(context).state.collectAsState()
    var step by rememberSaveable { mutableIntStateOf(0) }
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
            SettingsBottomBack(appText(if (step == 1) R.string.speech_model else R.string.embedding_model)) { step-- }
        }) else null) { padding ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()
                    .verticalScroll(key(step) { rememberScrollState() }).padding(padding),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SettingsPageTitle(appText(when (step) {
                        0 -> R.string.speech_model
                        1 -> R.string.embedding_model
                        else -> R.string.general_model
                    }))
                    Text(appText(R.string.setup_step, step + 1, 3),
                        Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    when (step) {
                        0 -> {
                            Surface(shape = com.locusable.admh.ui.components.AppShapes.container, color = settingsContainerColor()) {
                                Column(Modifier.padding(16.dp)) { ModelDownloadCard(speech, standalone = true) }
                            }
                            Button(onClick = { step = 1 }, enabled = speechState == ModelState.Ready,
                                shape = com.locusable.admh.ui.components.AppShapes.container, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(appText(R.string.next)) }
                        }
                        1 -> {
                            EmbeddingModelCard()
                            Button(onClick = { step = 2 }, enabled = embeddingState == EmbeddingModelState.Ready,
                                shape = com.locusable.admh.ui.components.AppShapes.container, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(appText(R.string.next)) }
                        }
                        else -> AiSettingsCard(AiProfile.GENERAL, continueLabel = appText(R.string.finish_setup),
                            onContinue = if (aiReady && speechState == ModelState.Ready && embeddingState == EmbeddingModelState.Ready) onFinish else null)
                    }
                }
            }
        }
    }
}
