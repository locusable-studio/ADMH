package com.locusable.admh.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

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
internal fun rememberMicrophoneAllowed(): MutableState<Boolean> {
    val context = LocalContext.current.applicationContext
    fun microphoneAllowed() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    val allowed = remember(context) { mutableStateOf(microphoneAllowed()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed.value = microphoneAllowed() }
    return allowed
}
