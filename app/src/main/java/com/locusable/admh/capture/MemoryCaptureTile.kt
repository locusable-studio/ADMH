package com.locusable.admh.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speech.SpeechModelStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine

internal fun canToggleMemoryCapture(context: Context): Boolean =
    AmbientRecorder.state.value.recording || (SpeechModelStore.get(context).state.value == ModelState.Ready &&
        hasMemoryCapturePermissions(context) && !com.locusable.admh.speaker.SpeakerEnrollment.active.value)

internal fun hasMemoryCapturePermissions(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

class MemoryCaptureTile : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listening: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = scope.launch {
            combine(AmbientRecorder.state, SpeechModelStore.get(this@MemoryCaptureTile).state, com.locusable.admh.speaker.SpeakerEnrollment.active) { state, _, _ -> state }
                .collect { render(it) }
        }
    }

    private fun render(state: CaptureState) {
        qsTile?.apply {
            label = appText(R.string.memory_capture_label)
            subtitle = appText(if (state.recording) R.string.capture_on else R.string.capture_off)
            this.state = if (!canToggleMemoryCapture(this@MemoryCaptureTile)) Tile.STATE_UNAVAILABLE
                else if (state.recording) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        if (!canToggleMemoryCapture(this) || AmbientRecorder.state.value.stopping) return
        if (AmbientRecorder.state.value.recording) {
            scope.launch {
                try { AmbientRecorder.stop(this@MemoryCaptureTile) }
                catch (error: CancellationException) { throw error }
                catch (_: Exception) { render(AmbientRecorder.state.value) }
            }
        } else {
            unlockAndRun {
                if (!canToggleMemoryCapture(this) || AmbientRecorder.state.value.recording) return@unlockAndRun
                try { AmbientRecorder.start(this) }
                catch (error: Exception) {
                    AmbientRecorder.mutableState.value = CaptureState(
                        error = error.message ?: appText(R.string.capture_interrupted))
                    render(AmbientRecorder.state.value)
                }
            }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
