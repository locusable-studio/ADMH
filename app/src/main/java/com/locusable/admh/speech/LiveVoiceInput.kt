package com.locusable.admh.speech

import android.content.Context
import com.locusable.admh.domain.text.hasTranscriptContent
import com.locusable.admh.speaker.SpeakerEnrollment
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

internal data class DictationAudio(val samples: FloatArray, val continues: Boolean)

internal class DictationSegments(private val create: () -> SpeechSegmenter) : java.io.Closeable {
    private val buffer = FloatArray(8 * 16_000)
    private var count = 0
    private var detector = create()

    fun accept(samples: FloatArray, emit: (DictationAudio) -> Unit) {
        var offset = 0
        while (offset < samples.size) {
            val size = minOf(512, samples.size - offset, buffer.size - count)
            samples.copyInto(buffer, count, offset, offset + size)
            count += size
            offset += size
            detector.accept(buffer, count)
            if (detector.shouldFinishRecording || count == buffer.size) flush(count == buffer.size, emit)
        }
    }
    fun finish(emit: (DictationAudio) -> Unit) {
        if (count > 0) flush(false, emit)
        emit(DictationAudio(FloatArray(0), false))
    }
    private fun flush(continues: Boolean, emit: (DictationAudio) -> Unit) {
        val voice = detector.finish(count)
        if (voice != null) emit(DictationAudio(buffer.copyOfRange(voice.start, if (continues) count else voice.end), continues))
        else if (!continues) emit(DictationAudio(FloatArray(0), false))
        detector.close()
        detector = create()
        count = 0
    }
    override fun close() = detector.close()
}

internal class DictationTranscriber(
    private val recognize: suspend (FloatArray) -> TimedTranscript,
    private val emit: suspend (String) -> Unit,
) {
    private var tail = FloatArray(0)
    private var pendingText = ""
    suspend fun accept(chunk: DictationAudio) {
        val audio = tail + chunk.samples
        if (audio.isEmpty()) { if (!chunk.continues) flushText(); return }
        val window = transcriptWindow(recognize(audio), audio.size, chunk.continues, 0)
        tail = window.retainedFrom?.let { audio.copyOfRange(it, audio.size) } ?: FloatArray(0)
        val text = window.committed.joinToString("") { it.text }.trim()
        pendingText = com.locusable.admh.domain.memory.MemoryTextSegments.join(pendingText, text)
        val sentences = com.locusable.admh.domain.memory.MemoryTextSegments.split(pendingText)
        pendingText = ""
        sentences.forEachIndexed { index, sentence ->
            val complete = sentence.trimEnd('”', '’', '」', '』', '"', '\'').lastOrNull() in listOf('。', '！', '？', '.', '!', '?')
            if (!chunk.continues || index < sentences.lastIndex || complete) {
                if (hasTranscriptContent(sentence)) emit(sentence)
            } else pendingText = sentence
        }
    }
    private suspend fun flushText() {
        if (hasTranscriptContent(pendingText)) emit(pendingText)
        pendingText = ""
    }
}

internal object LiveVoiceInput {
    suspend fun transcribe(context: Context, session: SpeakerEnrollment.Session,
        onAudioFinished: suspend () -> Unit, onText: suspend (String) -> Unit): Boolean = coroutineScope {
        val chunks = Channel<DictationAudio>(Channel.UNLIMITED)
        val capture = async(Dispatchers.IO) { SpeakerEnrollment.collect(context, session) }
        val producer = launch(Dispatchers.Default) {
            try {
                DictationSegments { SpeechSegmenter.create(context) }.use { segments ->
                    var consumed = 0
                    val enqueue: (DictationAudio) -> Unit = { chunks.trySend(it).getOrThrow() }
                    while (!capture.isCompleted) {
                        val fresh = session.snapshotAvailable(consumed)
                        consumed += fresh.size
                        segments.accept(fresh, enqueue)
                        delay(50)
                    }
                    val audio = capture.await()
                    session.close()
                    onAudioFinished()
                    if (consumed < audio.size) segments.accept(audio.copyOfRange(consumed, audio.size), enqueue)
                    segments.finish(enqueue)
                }
            } finally { chunks.close() }
        }
        var emitted = false
        val model = SpeechModelStore.get(context)
        val decoder = DictationTranscriber({ SenseVoiceEngine.transcribeTimed(model, it) }) {
            onText(it)
            emitted = true
        }
        for (chunk in chunks) decoder.accept(chunk)
        producer.join()
        emitted
    }
}
