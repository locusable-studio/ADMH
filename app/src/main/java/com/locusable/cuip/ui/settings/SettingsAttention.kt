package com.locusable.cuip.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.Badge
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.locusable.cuip.ai.AiSettings

internal data class SettingsAttention(val microphone: Boolean, val models: Boolean) {
    val needsAction: Boolean get() = microphone || models
}

@Composable
internal fun SettingsAttentionDot(color: Color) {
    Badge(modifier = Modifier.offset(x = 4.dp, y = (-4).dp), containerColor = color)
}

@Composable
internal fun rememberMicrophoneAllowed(): MutableState<Boolean> {
    val context = LocalContext.current.applicationContext
    fun microphoneAllowed() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    val allowed = remember(context) { mutableStateOf(microphoneAllowed()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed.value = microphoneAllowed() }
    return allowed
}

@Composable
internal fun rememberSettingsAttention(microphoneAllowed: Boolean, waitingForModels: Boolean): SettingsAttention {
    val context = LocalContext.current.applicationContext
    var models by remember(context, waitingForModels) { mutableStateOf(false) }
    if (waitingForModels) {
        val revision by AiSettings.changes.collectAsState()
        LaunchedEffect(context, revision) { models = !AiSettings.ready(context) }
    }
    return SettingsAttention(!microphoneAllowed, models)
}
