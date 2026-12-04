package com.locusable.admh.capture

import com.locusable.admh.speaker.SpeakerEnrollment
import com.locusable.admh.speaker.MicrophoneAccess
import kotlinx.coroutines.sync.withLock
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.*
import android.os.*
import androidx.core.content.ContextCompat
import com.locusable.admh.MainActivity
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.speech.*
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

internal data class CaptureState(val recording: Boolean = false, val stopping: Boolean = false,
    val startedAt: Long = 0, val error: String = "")

internal suspend fun recoverTranscriptionOnModelReady(model: Flow<ModelState>, recover: suspend () -> Unit) {
    model.map { it == ModelState.Ready }.distinctUntilChanged().filter { it }.collect { recover() }
}

internal object AmbientRecorder {
    internal val mutableState = MutableStateFlow(CaptureState())
    val state = mutableState.asStateFlow()
    private fun prefs(context: Context) = com.locusable.admh.data.settings.StoragePreferences.get(context, "ambient-capture")
    internal val recoveryCompleted = CompletableDeferred<Unit>()
    internal fun requested(context: Context): Boolean = prefs(context).getBoolean("enabled", false)
    internal fun rememberEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("enabled", enabled).apply()
        if (!enabled) MemoryRecoveryReceiver.dismiss(context)
    }
    fun resumeIfEnabled(context: Context) {
        if (requested(context) && canToggleMemoryCapture(context)) start(context)
    }
    fun recover(context: Context) {
        try {
            if (prefs(context).getBoolean("active", false) && !state.value.recording) {
                mutableState.value = CaptureState(error = appText(R.string.capture_interrupted))
                persist(context, false, appText(R.string.capture_interrupted))
            } else if (!state.value.recording) mutableState.value = CaptureState(error = prefs(context).getString("error", "").orEmpty())
            if (!state.value.recording) AmbientChunk.finishInterruptedSessions(context)
        } finally { recoveryCompleted.complete(Unit) }
    }
    suspend fun observeTranscriptionModel(context: Context) {
        recoveryCompleted.await()
        recoverTranscriptionOnModelReady(SpeechModelStore.get(context).state) {
            try {
                if (com.locusable.admh.data.AppStorage.available() && AmbientChunk.pending(context).isNotEmpty()) {
                    AmbientChunk.enqueueTranscription(context)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                android.util.Log.w("AmbientTranscription", "Could not enqueue recovery: ${error.javaClass.simpleName}")
            }
        }
    }
    fun start(context: Context) {
        check(hasMemoryCapturePermissions(context)) { appText(R.string.capture_permission_required) }
        if (state.value.recording || state.value.stopping || SpeakerEnrollment.isActive()) return
        rememberEnabled(context, true)
        ContextCompat.startForegroundService(context, Intent(context, AmbientCaptureService::class.java))
    }
    suspend fun stop(context: Context) {
        rememberEnabled(context, false)
        if (!state.value.recording && !state.value.stopping) return
        context.startService(Intent(context, AmbientCaptureService::class.java).setAction(AmbientCaptureService.STOP))
        withTimeout(5000) { state.first { !it.recording && !it.stopping } }
    }
    internal fun persist(context: Context, active: Boolean, error: String = "") {
        prefs(context).edit().putBoolean("active", active).putString("error", error).apply()
        if (active) MemoryRecoveryReceiver.dismiss(context)
    }
}

class AmbientCaptureService : Service() {
    companion object {
        internal const val STOP = "com.locusable.admh.STOP_CAPTURE"
        internal const val START_FROM_NOTIFICATION = "com.locusable.admh.START_CAPTURE_FROM_NOTIFICATION"
        private const val CHANNEL = "ambient-capture"
        private const val NOTICE = 4201
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile private var explicitStop = false
    private val recorderLock = Any()
    private var activeRecorder: AudioRecord? = null
    private var wake: PowerManager.WakeLock? = null
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!com.locusable.admh.data.AppStorage.available()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == STOP) {
            AmbientRecorder.rememberEnabled(this, false)
            explicitStop = true
            AmbientRecorder.mutableState.value = AmbientRecorder.state.value.copy(stopping = true)
            if (job == null) finish("") else cancelCapture()
            return START_NOT_STICKY
        }
        if (job?.isActive == true) return START_NOT_STICKY
        explicitStop = false
        try {
            check(hasMemoryCapturePermissions(this)) { appText(R.string.capture_permission_required) }
            check(SpeechModelStore.get(this).state.value == ModelState.Ready) { appText(R.string.capture_model_required) }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, appText(R.string.capture_channel), NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_MEMORY)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val stop = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction(STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_mic)
                .setContentTitle(appText(R.string.capture_recording)).setContentText(appText(R.string.capture_notification))
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .addAction(Notification.Action.Builder(null, appText(R.string.capture_stop), stop).build()).build()
            startForeground(NOTICE, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            if (intent?.action == START_FROM_NOTIFICATION) AmbientRecorder.rememberEnabled(this, true)
            job = scope.launch {
                var failure = ""
                try { MicrophoneAccess.mutex.withLock { check(!SpeakerEnrollment.isActive()) { appText(R.string.speaker_busy) }; capture(UUID.randomUUID().toString()) } }
                catch (error: CancellationException) { if (!explicitStop) failure = appText(R.string.capture_interrupted) }
                catch (error: Exception) {
                    android.util.Log.e("MemoryCapture", "Continuous recording failed", error)
                    failure = error.message ?: appText(R.string.capture_interrupted)
                }
                catch (_: LinkageError) { failure = appText(R.string.capture_model_required) }
                finally { withContext(NonCancellable + Dispatchers.Main) { finish(failure) } }
            }
        } catch (error: Exception) {
            android.util.Log.e("MemoryCapture", "Could not start microphone foreground service", error)
            finish(error.message ?: appText(R.string.capture_interrupted))
        }
        return START_NOT_STICKY
    }
    private fun finish(error: String) {
        wake?.let { if (it.isHeld) it.release() }; wake = null
        SpeakerEnrollment.interrupt()
        AmbientRecorder.persist(this, false, error)
        AmbientRecorder.mutableState.value = CaptureState(error = error)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    private suspend fun capture(session: String) {
        if (!hasMemoryCapturePermissions(this))
            throw SecurityException(appText(R.string.capture_permission_required))
        val minimum = AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0)
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16_000,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum * 2, 6400))
        var window: AmbientCaptureWindow? = null
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED)
            wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:ambient")
                .apply { setReferenceCounted(false); acquire(30 * 60_000L) }
            var renewed = SystemClock.elapsedRealtime()
            val captureContext = currentCoroutineContext()
            synchronized(recorderLock) {
                captureContext.ensureActive()
                recorder.startRecording()
                check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                activeRecorder = recorder
            }
            AmbientRecorder.persist(this, true)
            AmbientRecorder.mutableState.value = CaptureState(recording = true, startedAt = System.currentTimeMillis())
            val buffer = ShortArray(1600)
            val samples = AmbientCaptureWindow(
                SpeechSegmenter.create(this),
                create = { startedAt ->
                    check((AmbientChunk.pendingBytes(this) + com.locusable.admh.speaker.MemorySpeakerJobs.pendingBytes(this)) < 128L * 1024 * 1024 &&
                        com.locusable.admh.data.AppStorage.directory(this, "recordings/ambient").usableSpace > 64L * 1024 * 1024) {
                        appText(R.string.capture_storage_full)
                    }
                    AmbientChunk.create(this, session, startedAt)
                },
                enqueue = { id -> AmbientChunk.enqueue(this, id) },
            ).also { window = it }
            fun checkCaptureHealth() {
                check(SpeechModelStore.get(this).state.value == ModelState.Ready) { appText(R.string.capture_model_required) }
                if (recorder.activeRecordingConfiguration?.isClientSilenced == true) {
                    android.util.Log.e("MemoryCapture", "Microphone client silenced by system")
                    error(appText(R.string.capture_interrupted))
                }
            }

            var enrolling = false
            var deadline = SystemClock.elapsedRealtime() + AmbientChunk.MAX_DURATION_MILLIS
            while (true) {
                captureContext.ensureActive()
                val size = recorder.read(buffer, 0, minOf(buffer.size, samples.remaining), AudioRecord.READ_BLOCKING)
                if (size <= 0) captureContext.ensureActive()
                if (size < 0) {
                    android.util.Log.e("MemoryCapture", "AudioRecord.read returned $size")
                    error(appText(R.string.capture_interrupted))
                }
                val now = SystemClock.elapsedRealtime()
                if (now - renewed >= 15 * 60_000L) {
                    wake?.acquire(30 * 60_000L)
                    renewed = now
                }
                if (size > 0 && SpeakerEnrollment.route(buffer, size)) {
                    if (!enrolling) {
                        // Keep enrollment audio out of ambient PCM and do not join across it.
                        samples.finish(System.currentTimeMillis(), keepQuietPreRoll = false)
                        enrolling = true
                        deadline = now + AmbientChunk.MAX_DURATION_MILLIS
                    } else if (now >= deadline) {
                        checkCaptureHealth()
                        deadline = now + AmbientChunk.MAX_DURATION_MILLIS
                    }
                    continue
                }
                if (enrolling && size > 0) {
                    enrolling = false
                    deadline = now + AmbientChunk.MAX_DURATION_MILLIS
                }
                if (size > 0) samples.accept(buffer, size, System.currentTimeMillis() - size / 16)
                val naturalBoundary = samples.shouldFinish
                if (naturalBoundary || samples.remaining == 0 || now >= deadline) {
                    check(samples.hasNewAudio) { appText(R.string.capture_interrupted) }
                    checkCaptureHealth()
                    samples.finish(System.currentTimeMillis(), split = !naturalBoundary)
                    deadline = SystemClock.elapsedRealtime() + AmbientChunk.MAX_DURATION_MILLIS
                } else if (size == 0) {
                    delay(10)
                }
            }
        } finally {
            try {
                synchronized(recorderLock) {
                    activeRecorder = null
                    try { if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop() }
                    finally { recorder.release() }
                }
            } finally {
                try {
                    if (explicitStop) window?.finish(System.currentTimeMillis(), keepQuietPreRoll = false)
                } finally {
                    try { window?.close() } finally {
                        if (window?.awaitingContinuation == true) {
                            AmbientChunk.create(this, session, System.currentTimeMillis()).close()
                        }
                        if (AmbientChunk.pending(this).isNotEmpty()) AmbientChunk.enqueueTranscription(this)
                    }
                }
            }
        }
    }
    private fun cancelCapture() {
        job?.cancel()
        synchronized(recorderLock) {
            activeRecorder?.let {
                if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) it.stop()
            }
        }
    }

    override fun onDestroy() {
        cancelCapture()
        if (job == null) scope.cancel()
        else job?.invokeOnCompletion { scope.cancel() }
        super.onDestroy()
    }
}
