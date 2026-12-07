package com.locusable.admh.speaker

import android.content.Context
import android.media.*
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.capture.AmbientRecorder
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object MicrophoneAccess { val mutex = Mutex() }

internal object SpeakerEnrollment {
    private var session: Session? = null
    private val mutableActive = kotlinx.coroutines.flow.MutableStateFlow(false)
    val active: kotlinx.coroutines.flow.StateFlow<Boolean> = mutableActive
    @Synchronized fun isActive() = session != null
    @Synchronized fun begin(): Session {
        check(session == null)
        return Session().also { session = it; mutableActive.value = true }
    }
    @Synchronized fun route(samples: ShortArray, count: Int): Session? {
        val target = session ?: return null
        if (!target.interrupted) target.append(samples, count)
        return target
    }
    @Synchronized private fun release(target: Session) { if (session === target) { session = null; mutableActive.value = false } }

    class Session internal constructor() : java.io.Closeable {
        private val parts = ArrayList<FloatArray>()
        private var recording = false
        private var count = 0
        @Volatile var interrupted = false
            private set
        @Volatile private var closed = false
        @Volatile var finishRequested = false
            private set
        fun finishPart() { finishRequested = true }
        @Synchronized fun startPart() { check(!closed); parts.clear(); count=0; recording=true; finishRequested=false }
        @Synchronized internal fun append(samples: ShortArray, size: Int) {
            if (closed || !recording || count >= 16000*300) return
            val n = minOf(size,16000*300-count)
            parts.add(FloatArray(n) { samples[it]/32768f }); count+=n
        }
@Synchronized fun snapshot(from: Int = 0): FloatArray {
            require(from in 0..count)
            val result = FloatArray(count - from)
            var position = 0
            parts.forEach { part ->
                val begin = maxOf(0, from - position)
                if (begin < part.size) part.copyInto(result, maxOf(0, position - from), begin)
                position += part.size
            }
            return result
        }
        @Synchronized fun snapshotAvailable(from: Int): FloatArray = if (from <= count) snapshot(from) else FloatArray(0)
        @Synchronized fun sampleCount(): Int = count
        @Synchronized fun audioLevel(): Float {
            if (!recording) return 0f
            val samples = parts.lastOrNull() ?: return 0f
            if (samples.isEmpty()) return 0f
            return kotlin.math.sqrt(samples.sumOf { (it * it).toDouble() } / samples.size).toFloat()
        }
        @Synchronized fun stopPart(): FloatArray { recording=false; return snapshot().also { parts.clear();count=0 } }
        fun interrupt() { interrupted=true }
        override fun close() { release(this); synchronized(this) { closed=true; recording=false; parts.clear(); count=0 } }
    }

    suspend fun collect(context: Context, session: Session): FloatArray = coroutineScope {
        val capture = AmbientRecorder.state.value
        check(!capture.engaged || capture.recording) { appText(R.string.speaker_microphone_busy) }
        val wasAmbient = capture.recording
        val reader = if (!wasAmbient) launch(Dispatchers.IO) {
            MicrophoneAccess.mutex.withLock {
                check(!AmbientRecorder.state.value.engaged) { appText(R.string.speaker_microphone_busy) }
                if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    throw SecurityException(appText(R.string.microphone_denied))
                val minimum=AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
                check(minimum>0)
                val recorder=AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,maxOf(minimum*2,6400))
                try {
                    check(recorder.state==AudioRecord.STATE_INITIALIZED)
                    recorder.startRecording()
                    check(recorder.recordingState==AudioRecord.RECORDSTATE_RECORDING)
                    val buffer=ShortArray(1600)
                    while (isActive) {
                        val n=recorder.read(buffer,0,buffer.size,AudioRecord.READ_NON_BLOCKING)
                        check(n>=0 && recorder.activeRecordingConfiguration?.isClientSilenced != true) { appText(R.string.speaker_interrupted) }
                        if(n>0) session.append(buffer,n)
                        delay(20)
                    }
                } finally {
                    try { if(recorder.recordingState==AudioRecord.RECORDSTATE_RECORDING) recorder.stop() } finally { recorder.release() }
                }
            }
        } else null
        try {
            while (!session.finishRequested) {
                ensureActive()
                check(!session.interrupted && (!wasAmbient || AmbientRecorder.state.value.recording)) { appText(R.string.speaker_interrupted) }
                check(session.sampleCount() < 16000 * 300) { appText(R.string.speaker_recording_limit) }
                delay(50)
            }
            check(!session.interrupted && (!wasAmbient || AmbientRecorder.state.value.recording)) { appText(R.string.speaker_interrupted) }
            session.stopPart()
        } finally { withContext(NonCancellable) { reader?.cancelAndJoin() } }
    }
}
