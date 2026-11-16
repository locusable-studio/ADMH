package com.locusable.admh.speaker

import android.content.Context
import android.media.*
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.capture.AmbientRecorder
import com.k2fsa.sherpa.onnx.*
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
    @Synchronized fun route(samples: ShortArray, count: Int): Boolean {
        val target = session ?: return false
        target.append(samples, count)
        return true
    }
    @Synchronized private fun release(target: Session) { if (session === target) { session = null; mutableActive.value = false } }

    class Session internal constructor() : java.io.Closeable {
        private val parts = ArrayList<FloatArray>()
        private var recording = false
        private var count = 0
        @Volatile var interrupted = false
            private set
        @Volatile private var closed = false
        @Synchronized fun startPart() { check(!closed); parts.clear(); count=0; recording=true }
        @Synchronized internal fun append(samples: ShortArray, size: Int) {
            if (closed || !recording || count >= 16000*60) return
            val n = minOf(size,16000*60-count)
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
        @Synchronized fun stopPart(): FloatArray { recording=false; return snapshot().also { parts.clear();count=0 } }
        fun interrupt() { interrupted=true }
        override fun close() { release(this); synchronized(this) { closed=true; recording=false; parts.clear(); count=0 } }
    }
    @Synchronized fun interrupt() { session?.interrupt() }

    suspend fun collect(context: Context, session: Session, progress: (Int) -> Unit): FloatArray = coroutineScope {
        session.startPart()
        withTimeout(3000) {
            while (MicrophoneAccess.mutex.isLocked && !AmbientRecorder.state.value.recording) delay(20)
        }
        val wasAmbient = AmbientRecorder.state.value.recording
        val reader = if (!wasAmbient) launch(Dispatchers.IO) {
            MicrophoneAccess.mutex.withLock {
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
        val vad=Vad(context.assets,VadModelConfig(sileroVadModelConfig=SileroVadModelConfig(model="silero_vad.onnx",windowSize=512),sampleRate=16000,numThreads=1,provider="cpu"))
        try {
            withTimeout(65_000) {
                var processed=0;var voiced=0
                while (voiced<15*16000) {
                    ensureActive()
                    check(!session.interrupted && (!wasAmbient || AmbientRecorder.state.value.recording)) { appText(R.string.speaker_interrupted) }
                    val audio = session.snapshot(processed)
                    var offset = 0
                    while (offset + 512 <= audio.size) {
                        if (vad.compute(audio.copyOfRange(offset, offset + 512)) >= 0.5f) voiced += 512
                        offset += 512
                    }
                    val available = processed + audio.size
                    processed += offset
                    progress(minOf(15,voiced/16000))
                    if(available>=60*16000 && voiced<15*16000) error(appText(R.string.speaker_too_short))
                    delay(100)
                }
            }
            session.stopPart()
        } finally { withContext(NonCancellable) { try { reader?.cancelAndJoin() } finally { vad.release() } } }
    }
}
