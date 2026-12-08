package com.locusable.admh.capture

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.*
import android.os.*
import android.util.Log
import androidx.core.content.ContextCompat
import com.locusable.admh.MainActivity
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.AppStorage
import com.locusable.admh.speaker.MicrophoneAccess
import com.locusable.admh.speaker.SpeakerEnrollment
import com.locusable.admh.speech.*
import java.util.UUID
import java.util.concurrent.Executor
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock

internal enum class CapturePhase { Off, Starting, Recording, Waiting, Stopping }

internal data class CaptureState(val phase: CapturePhase = CapturePhase.Off, val error: String = "") {
    val engaged get() = phase != CapturePhase.Off
    val recording get() = phase == CapturePhase.Recording
    val stopping get() = phase == CapturePhase.Stopping
    val status get() = when (phase) {
        CapturePhase.Off -> R.string.capture_off_status
        CapturePhase.Starting -> R.string.capture_starting_status
        CapturePhase.Recording -> R.string.capture_on_status
        CapturePhase.Waiting -> R.string.capture_waiting_status
        CapturePhase.Stopping -> R.string.capture_stopping_status
    }
}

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
        if (!state.value.engaged && requested(context) && canToggleMemoryCapture(context)) start(context)
    }
    fun recover(context: Context) {
        try {
            val error = if (prefs(context).getBoolean("active", false)) {
                appText(R.string.capture_interrupted).also { persist(context, false, it) }
            } else prefs(context).getString("error", "").orEmpty()
            mutableState.update { if (it.engaged) it else CaptureState(error = error) }
            AmbientChunk.finishInterruptedSessions(context)
        } finally { recoveryCompleted.complete(Unit) }
    }
    suspend fun observeTranscriptionModel(context: Context) {
        recoveryCompleted.await()
        recoverTranscriptionOnModelReady(SpeechModelStore.get(context).state) {
            try {
                if (AppStorage.available() && AmbientChunk.pending(context).isNotEmpty()) AmbientChunk.enqueueTranscription(context)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w("AmbientTranscription", "Could not enqueue recovery: ${error.javaClass.simpleName}")
            }
        }
    }
    fun start(context: Context) {
        if (state.value.engaged || SpeakerEnrollment.isActive()) return
        check(hasMemoryCapturePermissions(context)) { appText(R.string.capture_permission_required) }
        rememberEnabled(context, true)
        mutableState.value = CaptureState(CapturePhase.Starting)
        try {
            ContextCompat.startForegroundService(context, Intent(context, AmbientCaptureService::class.java))
        } catch (error: Exception) {
            mutableState.value = CaptureState(error = error.message ?: appText(R.string.capture_interrupted))
            throw error
        }
    }
    suspend fun stop(context: Context) {
        try {
            if (AppStorage.available(context)) rememberEnabled(context, false)
        } catch (error: Exception) {
            Log.e("MemoryCapture", "Could not save recording stop", error)
        }
        val stateBeforeStop = state.value
        if (!stateBeforeStop.engaged) return
        if (!stateBeforeStop.stopping) {
            mutableState.value = CaptureState(CapturePhase.Stopping)
            try {
                context.startService(Intent(context, AmbientCaptureService::class.java).setAction(AmbientCaptureService.STOP))
            } catch (error: Exception) {
                mutableState.value = stateBeforeStop
                throw error
            }
        }
        withTimeout(5000) { state.first { !it.engaged } }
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
        private const val TAG = "MemoryCapture"
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var lastStartId = 0
    private var explicitStop = false
    private var foreground = false
    private val audioManager by lazy { getSystemService(AudioManager::class.java) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val notificationActions by lazy {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_MEMORY)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction(STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        open to Notification.Action.Builder(null, appText(R.string.capture_stop), stop).build()
    }

    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == STOP) {
            explicitStop = true
            AmbientRecorder.mutableState.value = CaptureState(CapturePhase.Stopping)
            try {
                if (AppStorage.available() && AmbientRecorder.requested(this)) AmbientRecorder.rememberEnabled(this, false)
            } catch (error: Exception) {
                Log.e(TAG, "Could not save recording stop", error)
            } finally {
                job?.cancel() ?: finish("")
            }
            return START_NOT_STICKY
        }
        if (job != null) return START_NOT_STICKY
        if (AmbientRecorder.state.value.stopping) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        try {
            checkPrerequisites()
            val fromNotification = intent?.action == START_FROM_NOTIFICATION
            if (!fromNotification && !AmbientRecorder.requested(this)) {
                finish("")
                return START_NOT_STICKY
            }
            AmbientRecorder.mutableState.value = CaptureState(CapturePhase.Starting)
            notifications.createNotificationChannel(NotificationChannel(CHANNEL, appText(R.string.capture_channel), NotificationManager.IMPORTANCE_LOW))
            startForeground(NOTICE, notification(CapturePhase.Starting), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            foreground = true
            if (fromNotification) AmbientRecorder.rememberEnabled(this, true)
            explicitStop = false
            job = scope.launch(start = CoroutineStart.LAZY) {
                var failure = ""
                try {
                    AmbientRecorder.recoveryCompleted.await()
                    AmbientRecorder.persist(this@AmbientCaptureService, true)
                    withContext(Dispatchers.IO) {
                        MicrophoneAccess.mutex.withLock {
                            runAmbientCaptureWithRetry(::waitForMicrophone, { publish(CapturePhase.Waiting) }) { healthy ->
                                capture(UUID.randomUUID().toString(), healthy)
                            }
                        }
                    }
                } catch (_: CancellationException) {
                    if (!explicitStop) failure = appText(R.string.capture_interrupted)
                } catch (error: Exception) {
                    Log.e(TAG, "Continuous recording failed", error)
                    failure = if (error is AmbientMicUnavailable) appText(R.string.capture_interrupted)
                    else error.message ?: appText(R.string.capture_interrupted)
                } catch (_: LinkageError) {
                    failure = appText(R.string.capture_model_required)
                } finally {
                    finish(failure)
                }
            }
            job?.start()
        } catch (error: Exception) {
            Log.e(TAG, "Could not start microphone foreground service", error)
            finish(error.message ?: appText(R.string.capture_interrupted))
        }
        return START_NOT_STICKY
    }

    private fun notification(phase: CapturePhase): Notification = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_mic)
        .setContentTitle(appText(if (phase == CapturePhase.Recording) R.string.capture_recording else R.string.memory_capture_label))
        .setContentText(appText(if (phase == CapturePhase.Recording) R.string.capture_notification else CaptureState(phase).status))
        .setContentIntent(notificationActions.first).setOngoing(true).setOnlyAlertOnce(true)
        .addAction(notificationActions.second).build()

    private suspend fun publish(phase: CapturePhase) = withContext(Dispatchers.Main.immediate) {
        val state = AmbientRecorder.state.value
        if (!state.stopping && state.phase != phase) {
            AmbientRecorder.mutableState.value = CaptureState(phase)
            notifications.notify(NOTICE, notification(phase))
        }
    }

    private fun finish(error: String) {
        try {
            if (AppStorage.available()) AmbientRecorder.persist(this, false, error)
        } catch (failure: Exception) {
            Log.e(TAG, "Could not save recording state", failure)
        } finally {
            if (foreground) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                foreground = false
            }
            stopSelf(lastStartId)
            job = null
            AmbientRecorder.mutableState.value = CaptureState(error = error)
        }
    }

    private fun checkPrerequisites() {
        if (!hasMemoryCapturePermissions(this)) throw SecurityException(appText(R.string.capture_permission_required))
        check(SpeechModelStore.get(this).state.value == ModelState.Ready) { appText(R.string.capture_model_required) }
    }

    private suspend fun waitForMicrophone() {
        fun available() = audioManager.mode == AudioManager.MODE_NORMAL &&
            audioManager.activeRecordingConfigurations.none {
                isCompetingMicInput(it.clientAudioSource, it.isClientSilenced)
            }
        checkPrerequisites()
        if (available()) return
        publish(CapturePhase.Waiting)
        val changed = Channel<Unit>(Channel.CONFLATED)
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) { changed.trySend(Unit) }
        }
        val modeListener = if (Build.VERSION.SDK_INT >= 31) AudioManager.OnModeChangedListener { changed.trySend(Unit) } else null
        audioManager.registerAudioRecordingCallback(callback, null)
        try {
            if (Build.VERSION.SDK_INT >= 31 && modeListener != null) audioManager.addOnModeChangedListener(mainExecutor, modeListener)
            try {
                do {
                    checkPrerequisites()
                    if (available()) return
                    withTimeoutOrNull(2500) { changed.receive() }
                } while (true)
            } finally {
                if (Build.VERSION.SDK_INT >= 31 && modeListener != null) audioManager.removeOnModeChangedListener(modeListener)
            }
        } finally {
            audioManager.unregisterAudioRecordingCallback(callback)
            changed.close()
        }
    }

    private suspend fun capture(session: String, healthy: () -> Unit) {
        checkPrerequisites()
        val minimum = AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0)
        val recorder = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16_000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum * 2, 6400))
        } catch (error: IllegalStateException) {
            throw AmbientMicUnavailable("Recorder initialization failed", error)
        }
        val signal = AmbientMicSignal()
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                signal.report(configs.firstOrNull()?.isClientSilenced)
            }
        }
        var registered = false
        var wake: PowerManager.WakeLock? = null
        var window: AmbientCaptureWindow? = null
        var borrower: SpeakerEnrollment.Session? = null
        var sharedStream = false
        try {
            if (recorder.state != AudioRecord.STATE_INITIALIZED) throw AmbientMicUnavailable("Recorder initialization failed")
            recorder.registerAudioRecordingCallback(Executor { it.run() }, callback)
            registered = true
            currentCoroutineContext().ensureActive()
            try {
                recorder.startRecording()
            } catch (error: IllegalStateException) {
                throw AmbientMicUnavailable("Recorder start failed", error)
            }
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw AmbientMicUnavailable("Recorder did not start")
            val wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:ambient")
                .apply { setReferenceCounted(false); acquire(30 * 60_000L) }
            wake = wakeLock
            var renewed = SystemClock.elapsedRealtime()
            val samples = AmbientCaptureWindow(
                SpeechSegmenter.create(this),
                create = { startedAt ->
                    check((AmbientChunk.pendingBytes(this) + com.locusable.admh.speaker.MemorySpeakerJobs.pendingBytes(this)) < 128L * 1024 * 1024 &&
                        AppStorage.directory(this, "recordings/ambient").usableSpace > 64L * 1024 * 1024) {
                        appText(R.string.capture_storage_full)
                    }
                    AmbientChunk.create(this, session, startedAt)
                },
                enqueue = { id -> AmbientChunk.enqueue(this, id) },
            ).also { window = it }
            val buffer = ShortArray(1600)
            var deadline = 0L
            streamAmbientMic(
                signal,
                refresh = {
                    val before = signal.current
                    signal.refresh(before, recorder.activeRecordingConfiguration?.isClientSilenced)
                    checkPrerequisites()
                    val now = SystemClock.elapsedRealtime()
                    if (now - renewed >= 15 * 60_000L) {
                        wakeLock.acquire(30 * 60_000L)
                        renewed = now
                    }
                },
                read = { discard -> recorder.read(buffer, 0, if (discard) buffer.size else minOf(buffer.size, samples.remaining), AudioRecord.READ_NON_BLOCKING) },
                discardAfterGap = (recorder.bufferSizeInFrames + buffer.size - 1) / buffer.size + 1,
                onGap = {
                    borrower?.interrupt()
                    borrower = null
                    sharedStream = false
                    publish(CapturePhase.Waiting)
                    samples.finish(System.currentTimeMillis(), keepQuietPreRoll = false)
                },
                healthy = healthy,
                consume = { size, now ->
                    if (!AmbientRecorder.state.value.recording) {
                        publish(CapturePhase.Recording)
                        deadline = now + AmbientChunk.MAX_DURATION_MILLIS
                    }
                    borrower = SpeakerEnrollment.route(buffer, size)
                    if (borrower != null) {
                        if (!sharedStream) samples.finish(System.currentTimeMillis(), keepQuietPreRoll = false)
                        sharedStream = true
                    } else {
                        if (sharedStream) deadline = now + AmbientChunk.MAX_DURATION_MILLIS
                        sharedStream = false
                        samples.accept(buffer, size, System.currentTimeMillis() - size / 16)
                        val naturalBoundary = samples.shouldFinish
                        if (naturalBoundary || samples.remaining == 0 || now >= deadline) {
                            samples.finish(System.currentTimeMillis(), split = !naturalBoundary)
                            deadline = now + AmbientChunk.MAX_DURATION_MILLIS
                        }
                    }
                },
            )
        } finally {
            borrower?.interrupt()
            try {
                try { if (registered) recorder.unregisterAudioRecordingCallback(callback) }
                finally {
                    try { if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop() }
                    finally { recorder.release() }
                }
            } finally {
                try {
                    if (wake?.isHeld == true) wake.release()
                    if (AmbientRecorder.state.value.stopping) window?.finish(System.currentTimeMillis(), keepQuietPreRoll = false)
                } finally {
                    try { window?.close() } finally {
                        if (window?.awaitingContinuation == true) AmbientChunk.create(this, session, System.currentTimeMillis()).close()
                        if (AmbientChunk.pending(this).isNotEmpty()) AmbientChunk.enqueueTranscription(this)
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        job?.let {
            AmbientRecorder.mutableState.value = CaptureState(CapturePhase.Stopping)
            it.cancel()
        }
        scope.cancel()
        super.onDestroy()
    }
}

internal fun isCompetingMicInput(source: Int, silenced: Boolean): Boolean =
    !silenced && source != MediaRecorder.AudioSource.REMOTE_SUBMIX

internal class AmbientMicUnavailable(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

internal class AmbientMicSignal {
    data class Status(val silenced: Boolean = false, val gaps: Long = 0)
    private val state = MutableStateFlow(Status())
    val current get() = state.value

    fun report(silenced: Boolean?) {
        if (silenced != null) state.update { it.withSilence(silenced) }
    }
    fun refresh(before: Status, silenced: Boolean?) {
        if (silenced != null) state.compareAndSet(before, before.withSilence(silenced))
    }
    suspend fun awaitChange(before: Status) {
        withTimeoutOrNull(1000) { state.first { it != before } }
    }
    private fun Status.withSilence(silenced: Boolean) = if (this.silenced == silenced) this
        else Status(silenced, gaps + if (silenced) 1 else 0)
}

internal suspend fun runAmbientCaptureWithRetry(
    awaitAvailable: suspend () -> Unit,
    onWaiting: suspend () -> Unit,
    pause: suspend (Long) -> Unit = { delay(it) },
    attempt: suspend (() -> Unit) -> Unit,
) {
    var failures = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        awaitAvailable()
        currentCoroutineContext().ensureActive()
        try {
            attempt { failures = 0 }
            return
        } catch (error: AmbientMicUnavailable) {
            if (failures == 4) throw error
            Log.w("MemoryCapture", "Retrying microphone after ${error.message}")
            onWaiting()
            pause(1000L shl failures++)
        }
    }
}

internal suspend fun streamAmbientMic(
    signal: AmbientMicSignal,
    refresh: () -> Unit,
    read: (discard: Boolean) -> Int,
    discardAfterGap: Int,
    onGap: suspend () -> Unit,
    healthy: () -> Unit,
    consume: suspend (size: Int, now: Long) -> Unit,
    clock: () -> Long = SystemClock::elapsedRealtime,
    pause: suspend (Long) -> Unit = { delay(it) },
) {
    val captureContext = currentCoroutineContext()
    var gaps = 0L
    var lastAudio = clock()
    var healthySince = -1L
    var nextRefresh = lastAudio
    var nextRead = lastAudio
    var discard = 0
    fun readChecked(discard: Boolean): Int {
        val size = read(discard)
        captureContext.ensureActive()
        if (size == AudioRecord.ERROR_BAD_VALUE) error("Invalid microphone buffer")
        if (size < 0) throw AmbientMicUnavailable("AudioRecord.read returned $size")
        return size
    }
    while (true) {
        captureContext.ensureActive()
        val now = clock()
        if (now >= nextRefresh) {
            refresh()
            nextRefresh = now + 1000
        }
        val before = signal.current
        if (before.gaps != gaps) {
            gaps = before.gaps
            onGap()
            discard = discardAfterGap
            healthySince = -1
        }
        if (before.silenced) {
            signal.awaitChange(before)
            if (signal.current == before) readChecked(true)
            lastAudio = clock()
            continue
        }
        val size = readChecked(discard > 0)
        if (signal.current != before) continue
        if (discard > 0) {
            discard = if (size == 0) 0 else discard - 1
            lastAudio = now
        } else if (size > 0) {
            if (healthySince < 0 || now - lastAudio > 1000) healthySince = now
            lastAudio = now
            if (now - healthySince >= 5000) healthy()
            consume(size, now)
        } else if (now - lastAudio >= 5000) {
            throw AmbientMicUnavailable("No data from microphone")
        }
        if (discard == 0) {
            nextRead = maxOf(nextRead + 100, now + 10)
            pause((nextRead - clock()).coerceAtLeast(1))
        }
    }
}
