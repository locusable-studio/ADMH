package com.locusable.admh.speech

import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object SenseVoiceEngine {
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var recognizer: OfflineRecognizer? = null
    private var releaseJob: Job? = null
    private var warmModels: SpeechModelStore? = null

    suspend fun setWarmModels(models: SpeechModelStore?) = withContext(Dispatchers.Default) {
        mutex.withLock {
            warmModels = models
            releaseJob?.cancel()
            if (models != null && models.state.value == ModelState.Ready) load(models)
            scheduleRelease()
        }
    }

    fun releaseForMemoryPressure() {
        scope.launch {
            mutex.withLock {
                releaseJob?.cancel()
                recognizer?.release()
                recognizer = null
            }
        }
    }

    suspend fun prepare(models: SpeechModelStore) = withContext(Dispatchers.Default) {
        mutex.withLock {
            load(models)
            scheduleRelease()
        }
    }

    suspend fun transcribe(models: SpeechModelStore, samples: FloatArray): String = withContext(Dispatchers.Default) {
        mutex.withLock {
            ensureActive()
            releaseJob?.cancel()
            try {
                val engine = load(models)
                ensureActive()
                val stream = engine.createStream()
                try {
                    stream.acceptWaveform(samples, 16_000)
                    engine.decode(stream)
                    ensureActive()
                    engine.getResult(stream).text.trim()
                } finally { stream.release() }
            } finally { scheduleRelease() }
        }
    }

suspend fun <T> withRecognizerReleased(restoreWarm: Boolean = false, block: () -> T): T = withContext(Dispatchers.Default) {
    mutex.withLock {
        ensureActive()
        releaseJob?.cancel()
        recognizer?.release()
        recognizer = null
        try { block() } finally {
            if (restoreWarm && warmModels != null) {
                releaseJob = scope.launch {
                    delay(5000)
                    mutex.withLock {
                        warmModels?.takeIf { it.state.value == ModelState.Ready }?.let { models ->
                            try { load(models) }
                            catch (_: Exception) { }
                            catch (_: LinkageError) { }
                        }
                    }
                }
            }
        }
    }
}

private fun load(models: SpeechModelStore): OfflineRecognizer {
        return recognizer ?: OfflineRecognizer(config = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(model = models.model.absolutePath,
                    language = "zh", useInverseTextNormalization = true),
                tokens = models.tokens.absolutePath,
                numThreads = Runtime.getRuntime().availableProcessors().coerceAtMost(4),
                provider = "cpu"
            )
        )).also { recognizer = it }
    }

    private fun scheduleRelease() {
        releaseJob?.cancel()
        if (warmModels != null) return
        releaseJob = scope.launch {
            delay(120_000)
            mutex.withLock {
                recognizer?.release()
                recognizer = null
            }
        }
    }
}
