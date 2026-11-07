package com.locusable.cuip.ai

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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

@Composable
internal fun AiSetupGate(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("onboarding", android.content.Context.MODE_PRIVATE) }
    var complete by rememberSaveable { mutableStateOf(preferences.getBoolean("ai_setup_seen", false)) }
    if (complete) content() else AiSetupScreen {
        preferences.edit().putBoolean("ai_setup_seen", true).apply()
        complete = true
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AiSetupScreen(onFinish: () -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    val profile = AiProfile.entries[step]
    val context = LocalContext.current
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
    BackHandler { if (step > 0) step-- else onFinish() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    if (step > 0) TextButton(onClick = { step-- }) { Text("上一步") }
                },
                actions = { TextButton(onClick = onFinish) { Text("跳过") } })
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().imePadding()
                .verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Text("第 ${step + 1} 步，共 2 步", style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                LinearProgressIndicator(progress = { (step + 1) / 2f }, modifier = Modifier.fillMaxWidth())
                Text(profile.title, style = MaterialTheme.typography.headlineMedium)
                key(profile) { AiSettingsCard(profile) }
                Button(onClick = { if (step == 0) step = 1 else onFinish() },
                    enabled = verified, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(if (step == 0) "下一步" else "完成")
                }
                Text("任一服务未验证时，新记录保存为普通笔记。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
