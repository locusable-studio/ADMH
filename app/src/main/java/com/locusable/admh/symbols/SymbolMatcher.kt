package com.locusable.admh.symbols

import android.content.Context
import java.io.FileInputStream
import java.nio.ByteOrder
import java.nio.channels.FileChannel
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
    external fun encode(model: ByteArray, tokenizer: ByteArray, texts: Array<ByteArray>): FloatArray
}

internal object SymbolMatcher {
    const val DEFAULT = "inventory_2"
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

    suspend fun match(context: Context, names: List<String>, store: EmbeddingModelStore = EmbeddingModelStore.get(context)): List<String> = withContext(Dispatchers.Default) {
        if (names.isEmpty()) return@withContext emptyList()
        require(names.size <= 20)
        val fallback = List(names.size) { DEFAULT }
        if (store.state.value != EmbeddingModelState.Ready) return@withContext fallback
        mutex.withLock {
            if (store.state.value != EmbeddingModelState.Ready) return@withLock fallback
            try {
                ensureActive()
                scheduleRelease()
                val vectors = run {
                    EmbeddingNative.encode(store.model.absolutePath.toByteArray(Charsets.UTF_8),
                        store.tokenizer.absolutePath.toByteArray(Charsets.UTF_8),
                        names.map { it.take(200).toByteArray(Charsets.UTF_8) }.toTypedArray())
                }
                ensureActive()
                check(vectors.size == names.size * 384 && vectors.all { it.isFinite() })
                val matches = nearest(context, vectors)
                if (store.state.value == EmbeddingModelState.Ready) matches else fallback
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { fallback }
        }
    }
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

    internal suspend fun nearest(context: Context, vectors: FloatArray): List<String> {
        require(vectors.isNotEmpty() && vectors.size % 384 == 0 && vectors.all { it.isFinite() })
        val count = vectors.size / 384
        val labels = context.assets.open("symbols/vectors.tsv").bufferedReader().use { it.readLines() }
        val matches = Array(count) { "" }
        val best = FloatArray(count) { -1f }
        val second = FloatArray(count) { -1f }
        context.assets.openFd("symbols/minilm-v1.f32").use { asset ->
            check(asset.length == labels.size.toLong() * 384 * 4)
            FileInputStream(asset.fileDescriptor).channel.use { channel ->
                val index = channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
                    .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                val row = FloatArray(384)
                labels.forEach { label ->
                    currentCoroutineContext().ensureActive()
                    index.get(row)
                    for (query in 0 until count) {
                        var score = 0f
                        for (d in 0 until 384) score += row[d] * vectors[query * 384 + d]
                        if (label == matches[query]) {
                            best[query] = maxOf(best[query], score)
                        } else if (score > best[query]) {
                            second[query] = best[query]
                            best[query] = score
                            matches[query] = label
                        } else second[query] = maxOf(second[query], score)
                    }
                }
            }
        }
        return matches.mapIndexed { index, label ->
            val confident = best[index] >= 0.86f || (best[index] >= 0.70f && best[index] - second[index] >= 0.06f)
            EmbeddingModelStore.VERSION + ":" + if (confident) label else "package_2"
        }
    }
}
