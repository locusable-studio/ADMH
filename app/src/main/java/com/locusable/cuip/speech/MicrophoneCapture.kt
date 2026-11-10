package com.locusable.cuip.speech

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal const val MAX_RECORDING_MILLIS = 30_000L

internal object MicrophoneCapture {
    suspend fun capture(context: Context, draft: RecordingDraft, answering: Boolean, stopRequested: AtomicBoolean,
        onLevel: (Float) -> Unit, onElapsed: (Long) -> Unit): FloatArray {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("麦克风权限已关闭，请重新授权")
        }
        val minimum = AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0) { "设备不支持所需的录音格式" }
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16_000,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum * 2, 6_400))
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED) { "无法打开麦克风" }
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "无法开始录音，请检查麦克风权限" }
            val startedAt = SystemClock.elapsedRealtime()
            val samples = FloatArray((16_000 * MAX_RECORDING_MILLIS / 1000).toInt())
            val buffer = ShortArray(1_600)
            SpeechSegmenter.create(context, if (answering) 16_000 * 20 else 80_000).use { segmenter ->
                var offset = 0
                var lastUpdate = -50L
                while (!stopRequested.get() && offset < samples.size &&
                    SystemClock.elapsedRealtime() - startedAt < MAX_RECORDING_MILLIS) {
                    currentCoroutineContext().ensureActive()
                    val count = recorder.read(buffer, 0, minOf(buffer.size, samples.size - offset), AudioRecord.READ_NON_BLOCKING)
                    check(count >= 0) { "录音中断，请重试" }
                    draft.append(buffer, count)
                    for (i in 0 until count) samples[offset + i] = buffer[i] / 32768f
                    if (count > 0) {
                        val energy = (0 until count).sumOf { val value = buffer[it] / 32768.0; value * value }
                        onLevel((sqrt(energy / count).toFloat() * 8f).coerceIn(0f, 1f))
                    }
                    offset += count
                    segmenter.accept(samples, offset)
                    if (segmenter.shouldFinishRecording) break
                    val elapsed = (SystemClock.elapsedRealtime() - startedAt).coerceAtMost(MAX_RECORDING_MILLIS)
                    if (elapsed - lastUpdate >= 50 && !stopRequested.get()) {
                        withContext(Dispatchers.Main) {
                            if (!stopRequested.get()) onElapsed(elapsed)
                        }
                        lastUpdate = elapsed
                    }
                    delay(20)
                }
                val speech = segmenter.finish(offset)
                return if (speech != null) samples.copyOf(offset) else FloatArray(0)
            }
        } finally {
            onLevel(0f)
            try { if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop() }
            finally { try { recorder.release() } finally { draft.finishAudio() } }
        }
    }
}
