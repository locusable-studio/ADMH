package com.locusable.admh.capture

import com.locusable.admh.speech.SpeechSegment
import com.locusable.admh.speech.SpeechSegmenter
import java.io.Closeable

/** Buffers quiet audio in memory; persists a window only after speech or for a pending join. */
internal class AmbientCaptureWindow(
    private val detector: SpeechSegmenter,
    private val create: (startedAt: Long) -> AmbientChunk,
    private val enqueue: (id: String) -> Unit,
) : Closeable {
    private val floats = FloatArray(AmbientChunk.MAX_SAMPLES)
    private val pcm = ShortArray(AmbientChunk.MAX_SAMPLES)
    private var count = 0
    private var startedAt = 0L
    private var anchorOnRead = true
    private var storedFrom = 0
    private var chunk: AmbientChunk? = null

    // When the last window hit the hard limit, keep the next window contiguous with its tail.
    var awaitingContinuation: Boolean = false
        private set

    val remaining: Int get() = floats.size - count
    val shouldFinish: Boolean get() = detector.shouldFinishRecording
    val hasNewAudio: Boolean get() = !anchorOnRead

    /** [firstSampleAt] is the wall-clock time of the first sample in this microphone read. */
    fun accept(samples: ShortArray, size: Int, firstSampleAt: Long) {
        require(size in 1..minOf(samples.size, remaining))
        if (anchorOnRead) {
            startedAt = (firstSampleAt - count / SAMPLES_PER_MILLISECOND).coerceAtLeast(0L)
            anchorOnRead = false
        }
        val existing = chunk
        if (existing == null) samples.copyInto(pcm, count, endIndex = size)
        repeat(size) { index -> floats[count + index] = samples[index] / 32768f }
        count += size
        detector.accept(floats, count)
        if (existing != null) {
            existing.append(samples, size)
        } else {
            val from = if (awaitingContinuation) 0 else detector.speechStart ?: return
            storedFrom = from
            val file = create(startedAt + from / SAMPLES_PER_MILLISECOND)
            chunk = file
            file.append(pcm, count - from, offset = from)
        }
    }

    /** [split] is a continuous hard-cap boundary, not a stop or an enrollment gap. */
    fun finish(at: Long, split: Boolean = false, keepQuietPreRoll: Boolean = true) {
        val file = chunk
        val hadContinuation = awaitingContinuation
        val speech = detector.finish(count)
        if (file != null) {
            val bounds = speech?.let { SpeechSegment(it.start - storedFrom, it.end - storedFrom) }
            val continues = split && speech != null
            file.seal(count - storedFrom, bounds, continues)
            file.close()
            chunk = null
            awaitingContinuation = continues
            enqueue(file.id)
        } else if (hadContinuation) {
            // No samples followed a forced split before the gap: flush its retained speech separately.
            val end = create(at)
            end.close()
            awaitingContinuation = false
            enqueue(end.id)
        }

        val carry = if (file == null && !hadContinuation && keepQuietPreRoll) minOf(QUIET_PRE_ROLL, count) else 0
        if (carry > 0) {
            pcm.copyInto(pcm, startIndex = count - carry, endIndex = count)
            floats.copyInto(floats, startIndex = count - carry, endIndex = count)
        }
        count = carry
        anchorOnRead = true
        detector.reset()
        if (carry > 0) detector.accept(floats, carry)
    }

    // Leave unsealed audio on disk for recovery after an interruption.
    override fun close() {
        try { chunk?.close() } finally { detector.close() }
    }

    private companion object {
        const val SAMPLES_PER_MILLISECOND = 16
        const val QUIET_PRE_ROLL = 5120 // 320 ms across a quiet-window boundary.
    }
}
