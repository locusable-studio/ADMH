package com.locusable.admh.symbols

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object EmbeddingNative {
    init {
        System.loadLibrary("onnxruntime")
        System.loadLibrary("admh-embedding")
    }
    external fun release()
    external fun encodeContent(model: ByteArray, tokenizer: ByteArray, texts: Array<ByteArray>): FloatArray
}

internal object SymbolMatcher {
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var releaseJob: Job? = null
    private var keepWarm = false

    suspend fun setWarm(context: Context, enabled: Boolean) = withContext(Dispatchers.Default) {
        mutex.withLock {
            if (!enabled && !keepWarm) return@withLock
            keepWarm = enabled
            releaseJob?.cancel()
            try {
                val store = EmbeddingModelStore.get(context)
                if (enabled && store.state.value == EmbeddingModelState.Ready) {
                    EmbeddingNative.encodeContent(store.model.absolutePath.toByteArray(Charsets.UTF_8),
                        store.tokenizer.absolutePath.toByteArray(Charsets.UTF_8),
                        arrayOf(" ".toByteArray(Charsets.UTF_8)))
                }
            } catch (error: Exception) {
                keepWarm = false
                throw error
            } catch (error: LinkageError) {
                keepWarm = false
                throw error
            } finally { scheduleRelease() }
        }
    }

    fun releaseForMemoryPressure() {
        scope.launch { mutex.withLock {
            releaseJob?.cancel()
            runCatching { EmbeddingNative.release() }
        } }
    }

    private fun scheduleRelease() {
        releaseJob?.cancel()
        if (keepWarm) return
        releaseJob = scope.launch {
            delay(120_000)
            mutex.withLock { if (!keepWarm) EmbeddingNative.release() }
        }
    }
    suspend fun <T> exclusive(block: () -> T): T = mutex.withLock { block() }

    suspend fun embedContent(context: Context, text: String): FloatArray? = withContext(Dispatchers.Default) {
        val store = EmbeddingModelStore.get(context)
        if (text.isBlank()) return@withContext null
        mutex.withLock {
            if (store.state.value != EmbeddingModelState.Ready) return@withLock null
            ensureActive()
            scheduleRelease()
            val vector = run {
                EmbeddingNative.encodeContent(store.model.absolutePath.toByteArray(Charsets.UTF_8),
                    store.tokenizer.absolutePath.toByteArray(Charsets.UTF_8), arrayOf(text.toByteArray(Charsets.UTF_8)))
            }
            ensureActive()
            check(vector.size == 384 && vector.all { it.isFinite() })
            if (store.state.value == EmbeddingModelState.Ready) vector else null
        }
    }

}
