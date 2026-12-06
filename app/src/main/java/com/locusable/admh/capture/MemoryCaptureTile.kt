package com.locusable.admh.capture

import android.content.Context
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speech.SpeechModelStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine

internal fun canToggleMemoryCapture(context: Context): Boolean =
    AmbientRecorder.state.value.engaged || (hasMemoryCapturePermissions(context) &&
        SpeechModelStore.get(context).state.value == ModelState.Ready && !com.locusable.admh.speaker.SpeakerEnrollment.active.value)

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
            subtitle = if (state.engaged) appText(state.status) else ""
            this.state = if (!canToggleMemoryCapture(this@MemoryCaptureTile)) Tile.STATE_UNAVAILABLE
                else if (state.engaged) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        if (!canToggleMemoryCapture(this) || AmbientRecorder.state.value.stopping) return
        if (AmbientRecorder.state.value.engaged) {
            scope.launch {
                try { AmbientRecorder.stop(this@MemoryCaptureTile) }
                catch (error: CancellationException) { throw error }
                catch (_: Exception) { render(AmbientRecorder.state.value) }
            }
        } else {
            unlockAndRun {
                if (!canToggleMemoryCapture(this) || AmbientRecorder.state.value.engaged) return@unlockAndRun
                if (!MemoryRecoveryReceiver.show(this)) {
                    Toast.makeText(this, appText(R.string.capture_notification_required), Toast.LENGTH_LONG).show()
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
