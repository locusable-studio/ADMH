package com.locusable.admh.ui.settings

import android.Manifest
import android.location.LocationManager
import android.widget.Toast
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.location.LocationPreference
import com.locusable.admh.location.PlaceHistory
import com.locusable.admh.ui.components.AppDialog
import kotlinx.coroutines.*

private data class LocationAccess(
    val granted: Boolean, val precise: Boolean, val enabled: Boolean, val available: Boolean, val request: () -> Unit,
)

@Composable
private fun rememberLocationAccess(): LocationAccess {
    val context = LocalContext.current
    val revision by LocationPreference.changes.collectAsState()
    val enabled = remember(context, revision) { LocationPreference.enabledAt(context) != 0L }
    var granted by remember(context) { mutableStateOf(LocationPreference.permitted(context)) }
    var precise by remember(context) { mutableStateOf(LocationPreference.precise(context)) }
    var available by remember(context) { mutableStateOf(false) }
    var enableOnReturn by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        granted = LocationPreference.permitted(context)
        precise = LocationPreference.precise(context)
        available = context.getSystemService(LocationManager::class.java)?.isLocationEnabled == true
        if (granted && enableOnReturn) LocationPreference.set(context, true)
        if (!granted && LocationPreference.enabledAt(context) != 0L) LocationPreference.set(context, false)
        enableOnReturn = false
    }
    val request = rememberPermissionRequest(Manifest.permission.ACCESS_COARSE_LOCATION, granted,
        R.string.location_permission, R.string.j_location_permission, openSettings = {
            enableOnReturn = true
            openPermissionSettings(context)
        }, optionalPermission = Manifest.permission.ACCESS_FINE_LOCATION) { allowed ->
        granted = allowed
        precise = LocationPreference.precise(context)
        if (allowed) LocationPreference.set(context, true)
    }
    return LocationAccess(granted, precise, granted && enabled, available, request)
}

@Composable
internal fun LocationPermissionRow() {
    val context = LocalContext.current
    val access = rememberLocationAccess()
    val hint = when {
        !access.granted -> appText(R.string.location_permission_description)
        !access.enabled -> appText(R.string.location_recording_off, appText(R.string.settings_section_recording))
        !access.available -> appText(R.string.j_location_unavailable)
        !access.precise -> appText(R.string.location_approximate)
        else -> appText(R.string.location_recording_on, appText(R.string.settings_section_recording))
    }
    OptionSwitch(appText(R.string.location_permission), hint, access.granted) {
        if (access.granted) openPermissionSettings(context) else access.request()
    }
}

@Composable
internal fun RecordingLocationSetting() {
    val context = LocalContext.current
    val access = rememberLocationAccess()
    val enabled = access.enabled
    val scope = rememberCoroutineScope()
    val history = remember(context) { PlaceHistory.get(context) }
    val revision by history.changes.collectAsState()
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    val hasHistory by produceState(false, revision, enabled) {
        value = !enabled && withContext(Dispatchers.IO) { history.days().isNotEmpty() }
    }
    OptionSwitch(appText(R.string.j_record_location),
        appText(if (enabled && !access.available) R.string.j_location_unavailable else R.string.j_record_location_hint),
        enabled, enabled = !clearing) { turnOn ->
        if (turnOn && !access.granted) access.request()
        else LocationPreference.set(context, turnOn)
    }
    if (enabled) {
        SettingsDivider()
        if (access.precise) {
            val changes by LocationPreference.changes.collectAsState()
            val allowed = remember(context, changes) { LocationPreference.systemLookup(context) }
            OptionSwitch(appText(R.string.location_system_lookup), appText(R.string.location_system_lookup_hint), allowed) {
                LocationPreference.setSystemLookup(context, it)
            }
        } else {
            SettingsRow(appText(R.string.location_precise), appText(R.string.location_approximate)) {
                openPermissionSettings(context)
            }
        }
    }
    if (hasHistory && !enabled) {
        SettingsDivider()
        val title = appText(R.string.j_clear_places)
        SettingsRow(title, titleColor = MaterialTheme.colorScheme.error, navigates = false,
            enabled = !clearing) { confirmClear = true }
        if (confirmClear) AppDialog(
            title = title,
            onDismissRequest = { confirmClear = false },
            text = { SettingsDialogText(appText(R.string.j_clear_places_hint)) },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(appText(R.string.cancel)) } },
            confirmButton = {
                Button(onClick = {
                    confirmClear = false
                    clearing = true
                    scope.launch {
                        try { withContext(Dispatchers.IO) { history.clear() } }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { Toast.makeText(context, appText(R.string.delete_failed), Toast.LENGTH_SHORT).show() }
                        finally { clearing = false }
                    }
                }, elevation = null, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                    Text(appText(R.string.delete))
                }
            },
        )
    }
}
