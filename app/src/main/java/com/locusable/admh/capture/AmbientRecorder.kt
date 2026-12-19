package com.locusable.admh.capture

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.*
import android.os.*
import android.util.Log
import com.locusable.admh.MainActivity
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.AppStorage
import com.locusable.admh.location.RecordingLocation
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

internal data class CaptureState(
    val phase: CapturePhase = CapturePhase.Off,
    val error: String = "",
    val tileRequest: String? = null,
) {
    val engaged get() = phase != CapturePhase.Off
    val recording get() = phase == CapturePhase.Recording
    val stopping get() = phase == CapturePhase.Stopping
    val blockedTileStart get() = if (engaged) null else tileRequest
    fun awaitingTileStart(id: String) = tileRequest == id && (phase == CapturePhase.Starting || phase == CapturePhase.Waiting)
    fun onMicrophone(phase: CapturePhase) = CaptureState(phase, tileRequest = if (phase == CapturePhase.Waiting) tileRequest else null)
    fun acceptsStart(id: String?) = phase == CapturePhase.Starting && tileRequest == id
    val tileActive get() = recording || phase == CapturePhase.Waiting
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
    @Synchronized internal fun rememberEnabled(context: Context, enabled: Boolean) {
        if (requested(context) != enabled) prefs(context).edit().putBoolean("enabled", enabled).apply()
    }
    // Serialize the first accepted wait/read with STOP, which must always be the last writer.
    @Synchronized internal fun saveProgress(context: Context, phase: CapturePhase) {
        val current = state.value
        if (!current.engaged || current.stopping) return
        try {
            val settings = prefs(context)
            if (phase == CapturePhase.Recording && !settings.getBoolean("active", false)) {
                persist(context, true, enabled = true)
            } else if (!settings.getBoolean("enabled", false)) {
                rememberEnabled(context, true)
            }
        } catch (error: Exception) {
            Log.w("MemoryCapture", "Could not save recording progress", error)
        }
    }
    fun resumeIfEnabled(context: Context, tileRequest: String?) {
        // MainActivity is exported. Only a matching, unconsumed tile tap can request a new recording.
        val retry = consumeTileRetry(tileRequest)
        if (!state.value.engaged && (retry || (requested(context) && com.locusable.admh.data.settings.AssistantPreferences.load(context).resumeRecording)) && canToggleMemoryCapture(context)) start(context)
    }
    internal fun consumeTileRetry(id: String?): Boolean {
        val current = state.value
        return id != null && current.blockedTileStart == id && mutableState.compareAndSet(current, CaptureState())
    }
    suspend fun recover(context: Context) {
        try {
            val error = try {
                if (prefs(context).getBoolean("active", false)) {
                    appText(R.string.capture_interrupted).also { persist(context, false, it) }
                } else prefs(context).getString("error", "").orEmpty()
            } catch (failure: Exception) {
                Log.w("MemoryCapture", "Could not recover recording state", failure)
                appText(R.string.capture_interrupted)
            }
            mutableState.update { if (it.engaged || it.blockedTileStart != null) it else CaptureState(error = error) }
            try {
                AmbientChunk.finishInterruptedSessions(context)
            } catch (failure: java.io.IOException) {
                Log.w("AmbientTranscription", "Cannot finish recording recovery, files retained", failure)
            }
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
    internal fun tileDenial(id: String?, error: Exception): CaptureState? {
        if (id == null || !state.value.awaitingTileStart(id)) return null
        if (error !is SecurityException && !(Build.VERSION.SDK_INT >= 31 && error is ForegroundServiceStartNotAllowedException)) return null
        return CaptureState(tileRequest = id)
    }
    fun start(context: Context, tileRequest: String? = null) {
        if (state.value.engaged || SpeakerEnrollment.isActive()) return
        check(hasMemoryCapturePermissions(context)) { appText(R.string.capture_permission_required) }
        mutableState.value = CaptureState(CapturePhase.Starting, tileRequest = tileRequest)
        try {
            val service = Intent(context, AmbientCaptureService::class.java).setIdentifier(tileRequest)
            checkNotNull(context.startForegroundService(service)) { appText(R.string.capture_interrupted) }
        } catch (error: Exception) {
            tileDenial(tileRequest, error)?.let { mutableState.value = it; return }
            mutableState.value = CaptureState(error = error.message ?: appText(R.string.capture_interrupted))
            throw error
        }
    }
    suspend fun stop(context: Context) {
        val stateBeforeStop = state.value
        if (stateBeforeStop.engaged) mutableState.value = CaptureState(CapturePhase.Stopping)
        else consumeTileRetry(stateBeforeStop.blockedTileStart)
        try {
            if (AppStorage.available(context)) rememberEnabled(context, false)
        } catch (error: Exception) {
            Log.e("MemoryCapture", "Could not save recording stop", error)
        }
        if (!stateBeforeStop.engaged) return
        if (!stateBeforeStop.stopping) {
            try {
                val command = Intent(context, AmbientCaptureService::class.java).setAction(AmbientCaptureService.STOP)
                checkNotNull(context.startService(command))
            } catch (error: Exception) {
                mutableState.value = stateBeforeStop
                throw error
            }
        }
        withTimeout(5000) { state.first { !it.engaged } }
    }
    internal fun persist(context: Context, active: Boolean, error: String = "", enabled: Boolean? = null) {
        val edit = prefs(context).edit().putBoolean("active", active).putString("error", error)
        if (enabled != null) edit.putBoolean("enabled", enabled)
        edit.apply()
    }
}

class AmbientCaptureService : Service() {
    companion object {
        internal const val STOP = "com.locusable.admh.STOP_CAPTURE"
        private const val CHANNEL = "ambient-capture"
        private const val NOTICE = 4201
        private const val TAG = "MemoryCapture"
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val places = RecordingLocation(this)
    private var job: Job? = null
    private var lastStartId = 0
    private var explicitStop = false
    private var foreground = false
    private var destroyed = false
    private val audioManager by lazy { getSystemService(AudioManager::class.java) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val notificationActions by lazy {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_OPEN_JOURNAL)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction(STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        open to Notification.Action.Builder(null, appText(R.string.capture_stop), stop).build()
    }

    override fun onCreate() {
        super.onCreate()
        scope.launch(Dispatchers.IO) {
            places.observe { enabled ->
                withContext(Dispatchers.Main.immediate) {
                    val phase = AmbientRecorder.state.value.phase
                    if (destroyed || !foreground || phase == CapturePhase.Stopping ||
                        (enabled && phase != CapturePhase.Recording)) return@withContext false
                    val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                        if (enabled) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
                    try {
                        startForeground(NOTICE, notification(phase), types)
                        true
                    } catch (_: Exception) { false }
                }
            }
        }
    }

    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == STOP) {
            explicitStop = true
            AmbientRecorder.mutableState.value = CaptureState(CapturePhase.Stopping)
            try {
                if (AppStorage.available()) AmbientRecorder.rememberEnabled(this, false)
            } catch (error: Exception) {
                Log.e(TAG, "Could not save recording stop", error)
            } finally {
                job?.cancel() ?: finish(CaptureState())
            }
            return START_NOT_STICKY
        }
        if (job != null) return START_NOT_STICKY
        val tileRequest = intent?.identifier
        explicitStop = false
        try {
            notifications.createNotificationChannel(NotificationChannel(CHANNEL, appText(R.string.capture_channel), NotificationManager.IMPORTANCE_LOW))
            // A queued STOP cancels microphone access, not the foreground obligation of the preceding start.
            try {
                startForeground(NOTICE, notification(CapturePhase.Starting), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } catch (error: Exception) {
                val denied = AmbientRecorder.tileDenial(tileRequest, error) ?: throw error
                finish(denied)
                return START_NOT_STICKY
            }
            foreground = true
            if (!AmbientRecorder.state.value.acceptsStart(tileRequest)) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                foreground = false
                stopSelf(startId)
                return START_NOT_STICKY
            }
            checkPrerequisites()
            job = scope.launch(start = CoroutineStart.LAZY) {
                var result = CaptureState()
                try {
                    AmbientRecorder.recoveryCompleted.await()
                    withContext(Dispatchers.IO) {
                        MicrophoneAccess.mutex.withLock {
                            runAmbientCaptureWithRetry(::waitForMicrophone, { publish(CapturePhase.Waiting, accepted = false) }) { healthy ->
                                try {
                                    capture(UUID.randomUUID().toString(), healthy)
                                } catch (error: AmbientMicUnavailable) {
                                    checkBackgroundMicAccess()
                                    throw error
                                }
                            }
                        }
                    }
                } catch (_: CancellationException) {
                    if (!explicitStop) result = CaptureState(error = appText(R.string.capture_interrupted))
                } catch (error: AmbientMicDenied) {
                    result = AmbientRecorder.tileDenial(tileRequest, error)
                        ?: CaptureState(error = appText(R.string.capture_permission_required))
                } catch (error: Exception) {
                    Log.e(TAG, "Continuous recording failed", error)
                    result = CaptureState(error = appText(R.string.capture_interrupted))
                } catch (_: LinkageError) {
                    result = CaptureState(error = appText(R.string.capture_model_required))
                } finally {
                    finish(result)
                }
            }
            job?.start()
        } catch (error: Exception) {
            Log.e(TAG, "Could not start microphone foreground service", error)
            finish(CaptureState(error = appText(R.string.capture_interrupted)))
        }
        return START_NOT_STICKY
    }

    private fun notification(phase: CapturePhase): Notification = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_mic)
        .setContentTitle(appText(if (phase == CapturePhase.Recording) R.string.capture_recording else R.string.memory_capture_label))
        .setContentText(appText(if (phase == CapturePhase.Recording) R.string.capture_notification else CaptureState(phase).status))
        .setContentIntent(notificationActions.first).setOngoing(true).setOnlyAlertOnce(true)
        .addAction(notificationActions.second).build()

    private suspend fun publish(phase: CapturePhase, accepted: Boolean = true) {
        if (accepted) AmbientRecorder.saveProgress(this, phase)
        withContext(Dispatchers.Main.immediate) {
            val state = AmbientRecorder.state.value
            if (!state.stopping && state.phase != phase) {
                AmbientRecorder.mutableState.value = state.onMicrophone(phase)
                notifications.notify(NOTICE, notification(phase))
            }
        }
    }

    private fun finish(result: CaptureState) {
        val stopping = AmbientRecorder.state.value.stopping
        val finalState = if (explicitStop || stopping) CaptureState() else result
        try {
            if (AppStorage.available()) AmbientRecorder.persist(this, false, finalState.error,
                enabled = if (explicitStop || finalState.blockedTileStart != null) false else null)
        } catch (failure: Exception) {
            Log.e(TAG, "Could not save recording state", failure)
        } finally {
            if (foreground) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                foreground = false
            }
            job = null
            val stopped = stopSelfResult(lastStartId)
            // Keep Stopping until Android delivers a newer STOP command already in its queue.
            if (stopped || destroyed || !stopping) AmbientRecorder.mutableState.value = finalState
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

    // Before Android 14 a microphone FGS could be promoted but still lack while-in-use access.
    @Suppress("DEPRECATION")
    private fun checkBackgroundMicAccess() {
        if (Build.VERSION.SDK_INT >= 34 || AmbientRecorder.state.value.tileRequest == null || audioManager.isMicrophoneMute) return
        val ops = getSystemService(AppOpsManager::class.java)
        val op = AppOpsManager.OPSTR_RECORD_AUDIO
        val uid = applicationInfo.uid
        if (ops.unsafeCheckOpRawNoThrow(op, uid, packageName) == AppOpsManager.MODE_FOREGROUND &&
            ops.unsafeCheckOpNoThrow(op, uid, packageName) == AppOpsManager.MODE_IGNORED) {
            throw AmbientMicDenied()
        }
    }

    private suspend fun capture(session: String, healthy: () -> Unit) {
        checkPrerequisites()
        val minimum = AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0)
        val bufferBytes = maxOf(minimum * 2, 16_000 * 2)
        val recorder = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16_000,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes)
        } catch (error: SecurityException) {
            throw AmbientMicDenied(error)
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
            microphoneOperation { recorder.registerAudioRecordingCallback(Executor { it.run() }, callback) }
            registered = true
            currentCoroutineContext().ensureActive()
            if (AmbientRecorder.state.value.stopping) throw CancellationException()
            try {
                microphoneOperation { recorder.startRecording() }
            } catch (error: IllegalStateException) {
                throw AmbientMicUnavailable("Recorder start failed", error)
            }
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw AmbientMicUnavailable("Recorder did not start")
            val startedAtElapsed = SystemClock.elapsedRealtime()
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
                    AmbientChunk.create(this, session, startedAt).also { places.onSpeech(session, startedAt) }
                },
                enqueue = { id -> AmbientChunk.enqueue(this, id) },
            ).also { window = it }
            val buffer = ShortArray(1600)
            val bufferFrames = recorder.bufferSizeInFrames
            val timeline = AmbientSampleClock(startedAtElapsed, bufferFrames)
            var deadline = 0L
            streamAmbientMic(
                signal,
                refresh = {
                    val before = signal.current
                    signal.refresh(before, microphoneOperation { recorder.activeRecordingConfiguration?.isClientSilenced })
                    checkBackgroundMicAccess()
                    checkPrerequisites()
                    val now = SystemClock.elapsedRealtime()
                    if (now - renewed >= 15 * 60_000L) {
                        wakeLock.acquire(30 * 60_000L)
                        renewed = now
                    }
                },
                read = { discard ->
                    val count = if (discard) buffer.size else minOf(buffer.size, samples.remaining)
                    val size = microphoneOperation { recorder.read(buffer, 0, count, AudioRecord.READ_NON_BLOCKING) }
                    // A short non-blocking read emptied the recorder; a window-limited read did not.
                    if (size in 1 until count) timeline.alignToReadEnd(SystemClock.elapsedRealtime(), size)
                    size
                },
                timeline = timeline,
                discardAfterGap = (bufferFrames + buffer.size - 1) / buffer.size + 1,
                onGap = {
                    checkBackgroundMicAccess()
                    borrower?.interrupt()
                    borrower = null
                    sharedStream = false
                    publish(CapturePhase.Waiting)
                    samples.finish(System.currentTimeMillis(), keepQuietPreRoll = false)
                },
                healthy = healthy,
                consume = { size, firstFrame ->
                    val firstSampleAt = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - firstFrame)
                    if (!AmbientRecorder.state.value.recording) publish(CapturePhase.Recording)
                    borrower = SpeakerEnrollment.route(buffer, size)
                    if (borrower != null) {
                        if (!sharedStream) samples.finish(firstSampleAt, keepQuietPreRoll = false)
                        sharedStream = true
                    } else {
                        sharedStream = false
                        if (!samples.hasNewAudio) deadline = firstFrame + AmbientChunk.MAX_DURATION_MILLIS
                        samples.accept(buffer, size, firstSampleAt)
                        val naturalBoundary = samples.shouldFinish
                        if (naturalBoundary || samples.remaining == 0 || timeline.endMillis >= deadline) {
                            samples.finish(firstSampleAt + (timeline.endMillis - firstFrame), split = !naturalBoundary)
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
        destroyed = true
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

internal class AmbientMicDenied(cause: SecurityException? = null) : SecurityException("Microphone access denied", cause)

internal inline fun <T> microphoneOperation(operation: () -> T): T = try {
    operation()
} catch (error: SecurityException) {
    throw AmbientMicDenied(error)
}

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

/** Monotonic frame positions at 16 kHz. A reader draining a backlog is not the capture clock. */
internal class AmbientSampleClock(startedAt: Long, private val bufferFrames: Int) {
    private var nextFrame = startedAt * 16
    val endMillis get() = nextFrame / 16

    fun alignToReadEnd(now: Long, size: Int) { nextFrame = now * 16 - size }

    fun advance(now: Long, size: Int): Long {
        // Bound drift by the audio the native buffer can actually contain.
        val first = nextFrame.coerceIn(now * 16 - maxOf(bufferFrames, size), now * 16 - size)
        nextFrame = first + size
        return first / 16
    }
}

internal suspend fun streamAmbientMic(
    signal: AmbientMicSignal,
    refresh: () -> Unit,
    read: (discard: Boolean) -> Int,
    discardAfterGap: Int,
    onGap: suspend () -> Unit,
    healthy: () -> Unit,
    consume: suspend (size: Int, firstFrameMillis: Long) -> Unit,
    clock: () -> Long = SystemClock::elapsedRealtime,
    pause: suspend (Long) -> Unit = { delay(it) },
    timeline: AmbientSampleClock = AmbientSampleClock(clock(), 16_000),
) {
    val captureContext = currentCoroutineContext()
    var gaps = 0L
    var lastAudio = clock()
    var healthySince = -1L
    var nextRefresh = lastAudio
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
        val readAt = clock()
        if (discard > 0 || size == 0) timeline.alignToReadEnd(readAt, 0)
        if (discard > 0) {
            discard = if (size == 0) 0 else discard - 1
            lastAudio = now
        } else if (size > 0) {
            if (healthySince < 0 || now - lastAudio > 1000) healthySince = now
            lastAudio = now
            if (now - healthySince >= 5000) healthy()
            consume(size, timeline.advance(readAt, size))
        } else if (now - lastAudio >= 5000) {
            throw AmbientMicUnavailable("No data from microphone")
        }
        if (discard == 0) {
            pause((timeline.endMillis + 100 - clock()).coerceAtLeast(1))
        }
    }
}
