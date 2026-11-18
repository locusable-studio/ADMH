package com.locusable.admh.ui.settings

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
import com.locusable.admh.ai.AiSettings

internal data class SettingsAttention(val permissions: Boolean, val models: Boolean) {
    val needsAction: Boolean get() = permissions || models
}

@Composable
internal fun rememberCapturePermissions(): com.locusable.admh.capture.RequiredPermissions {
    val context = LocalContext.current.applicationContext
    remember(context) { com.locusable.admh.capture.MemoryCapturePermissions.refresh(context) }
    val permissions by com.locusable.admh.capture.MemoryCapturePermissions.state.collectAsState()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        com.locusable.admh.capture.MemoryCapturePermissions.refresh(context)
    }
    return permissions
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
internal fun rememberSettingsAttention(requiredPermissionsReady: Boolean, waitingForModels: Boolean): SettingsAttention {
    val context = LocalContext.current.applicationContext
    var models by remember(context, waitingForModels) { mutableStateOf(false) }
    if (waitingForModels) {
        val revision by AiSettings.changes.collectAsState()
        LaunchedEffect(context, revision) { models = !AiSettings.ready(context) }
    }
    return SettingsAttention(!requiredPermissionsReady, models)
}
