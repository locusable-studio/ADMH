package com.locusable.cuip.speech

import com.locusable.cuip.data.RecordingStore

import android.Manifest
import android.os.SystemClock
import android.app.Application
import android.content.Context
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
import kotlinx.coroutines.flow.map
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

private val completionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

internal const val MAX_RECORDING_MILLIS = 30_000L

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

internal data class CapsuleRecords(
    val cards: List<SavedRecording> = emptyList(),
    val conversation: SavedRecording? = null,
    val issue: String = "",
    val confirmationDetails: String = "",
    val loaded: Boolean = false,
    val failed: Boolean = false,
)

class VoiceViewModel internal constructor(application: Application, private val recordsContext: Context) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, application)

    internal fun closeConfirmationSession() {
        RecordingStore.endConfirmationSession()
        completionScope.launch { RecordingStore.discardClosedConfirmations(recordsContext) }
    }

    private var presentation = 0L

    internal fun closeAssistant() {
        stop()
        presentation++
        mutableState.value = VoiceState.Idle
        mutableDraft.value = ""
        mutableLevel.value = 0f
        RecordingStore.closeConversation(recordsContext)
        closeConfirmationSession()
    }

    val models = ModelStore.get(application)
    internal fun cachedCards() = RecordingStore.cachedList(recordsContext)
        ?.filter { !it.archived && it.intakeComplete }

    internal val recordings = RecordingStore.changes.map { RecordingStore.list(recordsContext) }
    internal val capsuleRecords = kotlinx.coroutines.flow.combine(RecordingStore.changes, RecordingStore.confirmationSessions) { _, _ ->
        try {
            RecordingStore.discardClosedConfirmations(recordsContext)
            val records = RecordingStore.list(recordsContext)
            val conversation = RecordingStore.visibleConversation(recordsContext, records)
            CapsuleRecords(
                records.filter { !it.archived && it.intakeComplete },
                conversation,
                conversation?.let { RecordingStore.conversationIssue(recordsContext, it.id) }.orEmpty(),
                confirmationDetails = conversation?.let { RecordingStore.confirmationDetails(recordsContext, it.id) }.orEmpty(),
                loaded = true,
            )
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            CapsuleRecords(loaded = true, failed = true)
        }
    }

    internal val operationNotice = RecordingStore.operationNotice.map { notice -> notice?.takeIf { it.directory == recordsContext.filesDir.absolutePath } }
    internal suspend fun confirmationDeadline(id: String) = RecordingStore.confirmationDeadline(recordsContext, id)
    internal suspend fun expireConfirmations() = RecordingStore.discardClosedConfirmations(recordsContext)
    internal suspend fun archiveRecords(records: List<SavedRecording>) = RecordingStore.requestArchive(recordsContext, records)
    internal suspend fun archiveRecord(id: String) {
        val session = RecordingStore.confirmationSessions.value
        RecordingStore.get(recordsContext, id)?.let { RecordingStore.requestArchive(recordsContext, listOf(it), session) }
    }
    internal suspend fun setRecordColor(id: String, color: Int) = RecordingStore.setColor(recordsContext, id, color)
    private val mutableState = MutableStateFlow<VoiceState>(VoiceState.Idle)
    val state = mutableState.asStateFlow()
    private val mutableLevel = MutableStateFlow(0f)
    val level = mutableLevel.asStateFlow()
    private val mutableDraft = MutableStateFlow("")
    val draft = mutableDraft.asStateFlow()
    private val mutableBusy = MutableStateFlow(false)
    internal val busy = mutableBusy.asStateFlow()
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
        mutableBusy.value = true
        val currentPresentation = presentation
        recording = completionScope.launch {
            var recordedSamples = FloatArray(0)
            var draft: RecordingDraft? = null
            try {
                val conversation = RecordingStore.conversation(recordsContext)
                if (conversation?.aiState in setOf("pending", "awaiting_model")) {
                    if (currentPresentation == presentation) mutableState.value = VoiceState.Idle
                    return@launch
                }
                if (currentPresentation != presentation) return@launch
                val session = withContext(NonCancellable) {
                    RecordingDraft.begin(recordsContext, conversation).also { draft = it }
                }
                ensureActive()
                recordedSamples = withContext(Dispatchers.IO) { capture(session, conversation != null, currentPresentation) }
                ensureActive()
                if (recordedSamples.isNotEmpty() && currentPresentation == presentation) mutableState.value = VoiceState.Transcribing
                val detector = SpeechSegmenter()
                detector.accept(recordedSamples, recordedSamples.size)
                val speech = detector.finish(recordedSamples.size)
                val text = if (speech == null) "" else session.recognize(recordedSamples.copyOfRange(speech.start, speech.end)) {
                    SenseVoiceEngine.transcribe(models, it)
                }
                if (recordedSamples.isEmpty() || !hasTranscriptContent(text)) {
                    withContext(Dispatchers.IO) { session.discard() }
                    if (currentPresentation == presentation) mutableState.value = VoiceState.Empty("未识别到有效内容，本次未保存。")
                    return@launch
                }
                ensureActive()
                if (currentPresentation == presentation) mutableDraft.value = text
                if (currentPresentation == presentation) mutableState.value = VoiceState.Saving
                val savedId = withContext(Dispatchers.IO) { session.save(recordsContext, recordedSamples, text) }
                if (currentPresentation == presentation) mutableState.value = if (savedId == null) VoiceState.Empty("未识别到文字，本次未保存。") else VoiceState.Result(text)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (currentPresentation == presentation) mutableState.value = VoiceState.Failed(if (draft != null) "录音未完成，草稿已保留，将自动重试。" else error.message ?: "无法开始录音，请重试")
            } catch (_: LinkageError) {
                if (currentPresentation == presentation) mutableState.value = VoiceState.Failed("无法加载识别引擎，请重新安装应用")
            } finally {
                try {
                    draft?.let { session ->
                        try {
                            if (cancelRequested.get()) withContext(NonCancellable + Dispatchers.IO) { session.discard() }
                        } finally { RecordingDraft.release(session.id) }
                    }
                } finally { mutableBusy.value = false }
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

    private suspend fun capture(draft: RecordingDraft, answering: Boolean, currentPresentation: Long): FloatArray {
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
            val segmenter = SpeechSegmenter(if (answering) 16_000 * 20 else 80_000)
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
                    if (currentPresentation == presentation) mutableLevel.value = (sqrt(energy / count).toFloat() * 8f).coerceIn(0f, 1f)
                }
                offset += count
                segmenter.accept(samples, offset)
                if (segmenter.shouldFinishRecording) break
                val elapsed = (SystemClock.elapsedRealtime() - startedAt).coerceAtMost(MAX_RECORDING_MILLIS)
                if (elapsed - lastUpdate >= 50 && !stopRequested.get()) {
                    withContext(Dispatchers.Main) {
                        if (!stopRequested.get() && currentPresentation == presentation) mutableState.value = VoiceState.Recording(elapsed)
                    }
                    lastUpdate = elapsed
                }
                delay(20)
            }
            val speech = segmenter.finish(offset)
            return if (speech != null) samples.copyOf(offset) else FloatArray(0)
        } finally {
            mutableLevel.value = 0f
            try { if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop() }
            finally { try { recorder.release() } finally { draft.finishAudio() } }
        }
    }

}
