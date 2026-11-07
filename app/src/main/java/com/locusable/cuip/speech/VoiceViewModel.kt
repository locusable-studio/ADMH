package com.locusable.cuip.speech

import android.Manifest
import android.os.SystemClock
import android.app.Application
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

private val completionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

internal const val MAX_RECORDING_MILLIS = 15_000L

sealed interface VoiceState {
    data object Idle : VoiceState
    data class Recording(val elapsedMillis: Long) : VoiceState {
        val remainingSeconds: Int get() = ((MAX_RECORDING_MILLIS - elapsedMillis).coerceAtLeast(0) + 999).div(1000).toInt()
        val remainingFraction: Float get() = (1f - elapsedMillis.toFloat() / MAX_RECORDING_MILLIS).coerceIn(0f, 1f)
    }
    data object Transcribing : VoiceState
    data object Saving : VoiceState
    data class Result(val text: String) : VoiceState
    data class Empty(val message: String) : VoiceState
    data class Failed(val message: String) : VoiceState
}

class VoiceViewModel(application: Application) : AndroidViewModel(application) {
    val models = ModelStore.get(application)
    private val mutableState = MutableStateFlow<VoiceState>(VoiceState.Idle)
    val state = mutableState.asStateFlow()
    private val mutableLevel = MutableStateFlow(0f)
    val level = mutableLevel.asStateFlow()
    private val mutableDraft = MutableStateFlow("")
    val draft = mutableDraft.asStateFlow()
    private var recording: Job? = null
    private val stopRequested = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)

    fun permissionDenied() {
        mutableState.value = VoiceState.Failed("麦克风权限未开启，请在应用设置中开启。")
    }

    fun start() {
        if (recording?.isCompleted == false || models.state.value != ModelState.Ready) return
        if (ContextCompat.checkSelfPermission(getApplication(), Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permissionDenied()
            return
        }
        cancelRequested.set(false)
        stopRequested.set(false)
        mutableDraft.value = ""
        mutableLevel.value = 0f
        mutableState.value = VoiceState.Recording(0)
        viewModelScope.launch {
            try { SenseVoiceEngine.prepare(models) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { }
            catch (_: LinkageError) { }
        }
        recording = completionScope.launch {
            var recordedSamples = FloatArray(0)
            var draft: RecordingDraft? = null
            try {
                val session = withContext(NonCancellable) {
                    RecordingDraft.begin(getApplication()).also { draft = it }
                }
                ensureActive()
                val live = LiveTranscription(
                    recognize = { samples -> session.recognize(samples) { SenseVoiceEngine.transcribe(models, it) } },
                    onDraft = { mutableDraft.value = it }
                )
                val text = live.record { emit ->
                    val samples = withContext(Dispatchers.IO) { capture(emit, session) }
                    ensureActive()
                    recordedSamples = samples
                    if (samples.isNotEmpty()) mutableState.value = VoiceState.Transcribing
                }
                if (recordedSamples.isEmpty() || !hasTranscriptContent(text)) {
                    withContext(Dispatchers.IO) { session.discard() }
                    mutableState.value = VoiceState.Empty("未识别到有效内容，本次未保存。")
                    return@launch
                }
                ensureActive()
                mutableState.value = VoiceState.Saving
                val savedId = withContext(Dispatchers.IO) { session.save(getApplication(), recordedSamples, text) }
                mutableState.value = if (savedId == null) VoiceState.Empty("未识别到文字，本次未保存。") else VoiceState.Result(text)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableState.value = VoiceState.Failed(if (draft != null) "录音未完成，草稿已保留，将自动重试。" else error.message ?: "无法开始录音，请重试")
            } catch (_: LinkageError) {
                mutableState.value = VoiceState.Failed("无法加载识别引擎，请重新安装应用")
            } finally {
                draft?.let { session ->
                    try {
                        if (cancelRequested.get()) withContext(NonCancellable + Dispatchers.IO) { session.discard() }
                    } finally { RecordingDraft.release(session.id) }
                }
            }
        }
    }

    fun stop() {
        if (mutableState.value is VoiceState.Recording) {
            stopRequested.set(true)
            mutableState.value = VoiceState.Transcribing
        }
    }

    fun cancelRecording() {
        if (mutableState.value is VoiceState.Recording || mutableState.value == VoiceState.Transcribing) {
            cancelRequested.set(true)
            stopRequested.set(true)
            recording?.cancel()
            mutableDraft.value = ""
            mutableLevel.value = 0f
            mutableState.value = VoiceState.Empty("本次录音已取消")
        }
    }

    private suspend fun capture(emit: (FloatArray) -> Unit, draft: RecordingDraft): FloatArray {
        if (ContextCompat.checkSelfPermission(getApplication(), Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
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
            val segmenter = SpeechSegmenter()
            var emittedSpeech = false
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
                    mutableLevel.value = (sqrt(energy / count).toFloat() * 8f).coerceIn(0f, 1f)
                }
                offset += count
                if (!stopRequested.get()) {
                    segmenter.accept(samples, offset).forEach { segment ->
                        emittedSpeech = true
                        emit(samples.copyOfRange(segment.start, segment.end))
                    }
                }
                if (segmenter.shouldFinishRecording) break
                val elapsed = (SystemClock.elapsedRealtime() - startedAt).coerceAtMost(MAX_RECORDING_MILLIS)
                if (elapsed - lastUpdate >= 50 && !stopRequested.get()) {
                    withContext(Dispatchers.Main) {
                        if (!stopRequested.get()) mutableState.value = VoiceState.Recording(elapsed)
                    }
                    lastUpdate = elapsed
                }
                delay(20)
            }
            segmenter.finish(offset)?.let {
                emittedSpeech = true
                emit(samples.copyOfRange(it.start, it.end))
            }
            return if (emittedSpeech) samples.copyOf(offset) else FloatArray(0)
        } finally {
            mutableLevel.value = 0f
            try { if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop() }
            finally { try { recorder.release() } finally { draft.finishAudio() } }
        }
    }

}
