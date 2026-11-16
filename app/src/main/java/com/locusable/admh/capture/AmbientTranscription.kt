package com.locusable.admh.capture

import android.content.Context
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speech.SenseVoiceEngine
import com.locusable.admh.speech.SpeechModelStore
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

internal object AmbientTranscription {
    private val requests = Channel<Context>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    init {
        scope.launch {
            for (context in requests) {
                for (id in AmbientChunk.pending(context)) {
                    try { process(context, id) }
                    catch (error: CancellationException) { throw error }
                    catch (_: Exception) { android.util.Log.w("AmbientTranscription", "Chunk retained for background retry") }
                    catch (_: LinkageError) { android.util.Log.w("AmbientTranscription", "Speech engine unavailable; chunk retained") }
                }
            }
        }
    }

    fun kick(context: Context) {
        requests.trySend(context.applicationContext)
    }

    suspend fun process(context: Context, id: String): Boolean {
        val model = SpeechModelStore.get(context)
        check(model.state.value == ModelState.Ready) { appText(R.string.capture_model_required) }
        return AmbientChunk.process(context, id, { SenseVoiceEngine.transcribe(model, it) })
    }
}
