package com.locusable.admh.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.locusable.admh.data.AppStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class RequiredPermissions(val storage: Boolean, val microphone: Boolean, val battery: Boolean) {
    val ready: Boolean get() = storage && microphone && battery
}

internal object MemoryCapturePermissions {
    private val current = MutableStateFlow(RequiredPermissions(false, false, false))
    val state = current.asStateFlow()

    fun refresh(context: Context): RequiredPermissions = RequiredPermissions(
        AppStorage.available(),
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName),
    ).also { current.value = it }
}

internal fun hasMemoryCapturePermissions(context: Context): Boolean = MemoryCapturePermissions.refresh(context).ready
