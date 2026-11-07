package com.locusable.cuip.speech

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

internal class LiveTranscription(
    private val recognize: suspend (FloatArray) -> String,
    private val onDraft: (String) -> Unit
) {
    suspend fun record(capture: suspend ((FloatArray) -> Unit) -> Unit): String = coroutineScope {
        val segments = Channel<FloatArray>(Channel.UNLIMITED)
        var text = ""
        val worker = launch {
            for (samples in segments) {
                val sentence = recognize(samples).trim()
                ensureActive()
                if (sentence.isNotEmpty()) {
                    text = listOf(text, sentence).filter { it.isNotEmpty() }.joinToString(" ")
                    onDraft(text)
                }
            }
        }
        try {
            capture { segments.trySend(it).getOrThrow() }
            segments.close()
            worker.join()
            text
        } finally {
            segments.cancel()
            worker.cancelAndJoin()
        }
    }
}
