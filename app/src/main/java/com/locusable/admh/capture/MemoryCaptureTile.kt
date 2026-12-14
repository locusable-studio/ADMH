package com.locusable.admh.capture

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import com.locusable.admh.MainActivity
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speech.SpeechModelStore
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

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
                else if (state.tileActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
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
        } else if (isLocked) {
            unlockAndRun { startCapture() }
        } else {
            startCapture()
        }
    }

    private fun startCapture() = scope.launch {
        if (AmbientRecorder.state.value.engaged || !canToggleMemoryCapture(this@MemoryCaptureTile)) return@launch
        val id = UUID.randomUUID().toString()
        try {
            AmbientRecorder.start(this@MemoryCaptureTile, id)
            val result = AmbientRecorder.state.first { !it.awaitingTileStart(id) }
            if (result.blockedTileStart != id) return@launch
            if (isLocked || !canToggleMemoryCapture(this@MemoryCaptureTile)) {
                AmbientRecorder.consumeTileRetry(id)
                return@launch
            }
            val home = Intent(this@MemoryCaptureTile, MainActivity::class.java).setIdentifier(id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this@MemoryCaptureTile, 0, home,
                    PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE))
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(home)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            AmbientRecorder.consumeTileRetry(id)
            Log.w("MemoryCapture", "Could not start from tile", error)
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
