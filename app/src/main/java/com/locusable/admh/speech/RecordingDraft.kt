package com.locusable.admh.speech

import android.content.Context
import android.util.AtomicFile
import androidx.work.*
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.application.conversation.ConversationCoordinator
import com.locusable.admh.application.intake.IntakeWorker
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.conversation.ConversationLimit
import com.locusable.admh.domain.conversation.ConversationLimitReached
import com.locusable.admh.work.WorkQueue
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal class RecordingDraft private constructor(private val directory: File, val id: String) {
    private val metadata = AtomicFile(File(directory, "draft.json"))
    private val audio = File(directory, "audio.pcm")
    private val lock = Any()
    private var output: FileOutputStream? = null
    private var lastSync = 0
    private var written = 0

    val isFollowup: Boolean get() = read().optString("conversationId").isNotBlank()

    fun append(samples: ShortArray, count: Int) {
        if (count <= 0) return
        val bytes = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(count) { bytes.putShort(samples[it]) }
        val stream = output ?: FileOutputStream(audio, true).also { output = it }
        stream.write(bytes.array())
        written += count
        if (written - lastSync >= 16_000) { stream.fd.sync(); lastSync = written }
    }

    fun finishAudio() {
        output?.let { stream ->
            try { stream.fd.sync() } finally { stream.close(); output = null }
        }
    }

    suspend fun recognize(samples: FloatArray, recognize: suspend (FloatArray) -> String): String {
        val key = withContext(Dispatchers.Default) {
        val bytes = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { bytes.putShort((it * 32768f).toInt().coerceIn(-32768, 32767).toShort()) }
        MessageDigest.getInstance("SHA-256").digest(bytes.array()).joinToString("") { "%02x".format(it) }
        }
        val cached = withContext(Dispatchers.IO) {
            synchronized(lock) { read().optJSONObject("segments")?.let { if (it.has(key)) it.getString(key) else null } }
        }
        if (cached != null) return cached
        val text = recognize(samples).trim()
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                val json = read()
                val segments = json.optJSONObject("segments") ?: JSONObject()
                segments.put(key, text)
                write(json.put("segments", segments))
            }
        }
        return text
    }

    suspend fun save(context: Context, samples: FloatArray, text: String): String? {
        val json = read()
        val target = json.optString("conversationId")
        var history = json.optString("conversationHistory").takeIf { it.isNotBlank() }
        suspend fun saveNew() = CardRepository.save(context, samples, text, id, AiSettings.ready(context), history, harness = json.optBoolean("harness", false))
        val saved = if (target.isBlank()) {
            if (!json.optBoolean("harness") && ConversationLimit.userTurns(history?.let { org.json.JSONArray(it) }) >= ConversationLimit.MAX_TURNS) {
                ConversationCoordinator.prepareNextTurn(context, null, id.substringBefore('-').toLong())
                history = null
            }
            saveNew()
        } else try {
            ConversationCoordinator.appendConversation(context, target, json.getInt("conversationRevision"), id, samples, text)
                ?: if (json.optBoolean("harness")) saveNew() else null
        } catch (_: ConversationLimitReached) {
            ConversationCoordinator.prepareNextTurn(context, CardRepository.get(context, target), id.substringBefore('-').toLong())
            history = null
            saveNew()
        }
        if (saved == null) resumeInterrupted(context)
        discard()
        if (saved != null && CardRepository.get(context, saved)?.aiState == "pending")
            IntakeWorker.enqueue(context, saved, replace = json.optBoolean("harness"))
        return saved
    }

    suspend fun resumeInterrupted(context: Context) {
        if (!metadata.baseFile.isFile) return
        val json = read()
        val target = json.optString("conversationId")
        if (json.optBoolean("harness") && target.isNotBlank() &&
            com.locusable.admh.data.session.SessionStore.resumeInterruptedInput(context, target, json.optInt("conversationRevision")))
            IntakeWorker.enqueue(context, target, replace = true)
    }

    fun discard() {
        finishAudio()
        check(directory.deleteRecursively()) { "录音草稿清理失败，将自动重试" }
    }

    private fun read() = JSONObject(String(metadata.readFully(), Charsets.UTF_8))
    private fun write(json: JSONObject) {
        val stream = metadata.startWrite()
        try { stream.write(json.toString().toByteArray(Charsets.UTF_8)); metadata.finishWrite(stream) }
        catch (error: Throwable) { metadata.failWrite(stream); throw error }
    }

    companion object {
        private val active = ConcurrentHashMap.newKeySet<String>()
        private val recoveryMutex = Mutex()
        private fun root(context: Context) = com.locusable.admh.data.AppStorage.directory(context, "recordings/drafts").apply { mkdirs() }

        suspend fun begin(context: Context, conversation: CardRecord? = null): RecordingDraft = withContext(Dispatchers.IO) {
            var target = ConversationCoordinator.prepareNextTurn(context, conversation)
            if (target?.agentSessionId?.isNotBlank() == true && target.aiState == "pending")
                target = com.locusable.admh.data.session.SessionStore.interruptForInput(context, target) ?: target
            val id = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
            active.add(id)
            try {
                val draft = RecordingDraft(File(root(context), id).apply { check(mkdirs()) }, id)
                draft.write(JSONObject().put("id", id).put("segments", JSONObject()).put("harness", target == null || target.agentSessionId.isNotBlank())
                    .put("conversationId", target?.id ?: "").put("conversationRevision", target?.revision ?: 0)
                    .put("conversationHistory", ConversationCoordinator.modelHistory(context).toString()))
                enqueue(context, id, 20)
                draft
            } catch (error: Throwable) { active.remove(id); throw error }
        }

        fun release(id: String) { active.remove(id) }

        fun enqueue(context: Context, id: String, delaySeconds: Long = 0) {
            WorkQueue.enqueue<RecordingRecoveryWorker>(
                context, "recover-recording-$id", data = workDataOf("id" to id, "origin" to "new-record-v2"),
                delaySeconds = delaySeconds,
            )
        }

        internal fun recoverPending(context: Context) {
            root(context).listFiles().orEmpty()
                .filter { it.isDirectory && validDraftId(it.name) && File(it, "draft.json").isFile }
                .forEach { enqueue(context, it.name) }
        }

        private fun validDraftId(id: String): Boolean = id.matches(Regex("[0-9]+-[a-fA-F0-9-]+"))

        suspend fun recoverOne(context: Context, id: String, recognize: suspend (FloatArray) -> String): Boolean = recoveryMutex.withLock {
            if (!validDraftId(id)) return@withLock true
            if (id in active) return@withLock false
            val directory = File(root(context), id)
            if (!directory.isDirectory) return@withLock true
            val draft = RecordingDraft(directory, id)
            if (CardRepository.get(context, id) != null) {
                draft.discard()
                if (CardRepository.get(context, id)?.aiState == "pending") IntakeWorker.enqueue(context, id)
                return@withLock true
            }
            val bytes = if (draft.audio.exists()) draft.audio.readBytes() else ByteArray(0)
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val samples = FloatArray(bytes.size / 2) { buffer.short / 32768f }
            val speech = SpeechSegmenter.create(context).use { segmenter ->
                segmenter.accept(samples, samples.size)
                segmenter.finish(samples.size)
            }
            val text = if (speech == null) "" else draft.recognize(samples.copyOfRange(speech.start, speech.end), recognize)
            draft.save(context, samples, text)
            true
        }
    }
}

class RecordingRecoveryWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        if (!com.locusable.admh.data.AppStorage.available()) return Result.retry()
        if (inputData.getString("origin") != "new-record-v2") return Result.success()
        val id = inputData.getString("id") ?: return Result.failure()
        return try {
            val models = SpeechModelStore.get(applicationContext)
            val finished = withContext(Dispatchers.IO) {
                RecordingDraft.recoverOne(applicationContext, id) { samples ->
                    check(models.state.value == ModelState.Ready) { "语音模型尚未就绪" }
                    SenseVoiceEngine.transcribe(models, samples)
                }
            }
            if (finished) Result.success() else Result.retry()
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { Result.retry() }
        catch (_: LinkageError) { Result.retry() }
    }
}
