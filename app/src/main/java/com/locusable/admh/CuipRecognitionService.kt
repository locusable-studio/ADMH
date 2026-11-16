package com.locusable.admh

import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import com.locusable.admh.domain.text.hasTranscriptContent
import com.locusable.admh.speech.*
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.speech.MAX_RECORDING_MILLIS
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*

class CuipRecognitionService : RecognitionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private val stopped = AtomicBoolean(false)

    override fun onStartListening(intent: Intent?, listener: Callback) {
        if (job?.isCompleted == false) { listener.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY); return }
        val models = SpeechModelStore.get(this)
        if (models.state.value != ModelState.Ready) { listener.error(if (android.os.Build.VERSION.SDK_INT >= 31) SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE else SpeechRecognizer.ERROR_CLIENT); return }
        stopped.set(false)
        job = scope.launch {
            try {
                listener.readyForSpeech(Bundle())
                val samples = withContext(Dispatchers.IO) { capture() }
                listener.endOfSpeech()
                val text = if (samples.isEmpty()) "" else SenseVoiceEngine.transcribe(models, samples)
                if (hasTranscriptContent(text)) listener.results(Bundle().apply {
                    putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
                }) else listener.error(SpeechRecognizer.ERROR_NO_MATCH)
            } catch (error: CancellationException) { throw error }
            catch (_: SecurityException) { runCatching { listener.error(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) } }
            catch (_: Exception) { runCatching { listener.error(SpeechRecognizer.ERROR_AUDIO) } }
            catch (_: LinkageError) { runCatching { listener.error(SpeechRecognizer.ERROR_SERVER) } }
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun capture(): FloatArray {
        val minimum = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0)
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum * 2, 6400))
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED)
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val samples = FloatArray((16 * MAX_RECORDING_MILLIS).toInt())
            val buffer = ShortArray(1600)
            SpeechSegmenter.create(this).use { detector ->
                val start = SystemClock.elapsedRealtime()
                var count = 0
                while (!stopped.get() && count < samples.size && SystemClock.elapsedRealtime() - start < MAX_RECORDING_MILLIS) {
                    currentCoroutineContext().ensureActive()
                    val read = recorder.read(buffer, 0, minOf(buffer.size, samples.size - count), AudioRecord.READ_NON_BLOCKING)
                    check(read >= 0)
                    for (index in 0 until read) samples[count + index] = buffer[index] / 32768f
                    count += read
                    detector.accept(samples, count)
                    if (detector.shouldFinishRecording) break
                    if (read == 0) delay(10)
                }
                val speech = detector.finish(count)
                return if (speech != null) samples.copyOfRange(speech.start, speech.end) else FloatArray(0)
            }
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
        }
    }

    override fun onStopListening(listener: Callback) { stopped.set(true) }
    override fun onCancel(listener: Callback) { job?.cancel() }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
