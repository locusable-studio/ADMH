package com.locusable.admh.symbols

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal sealed interface EmbeddingModelState {
    data object Missing : EmbeddingModelState
    data class Downloading(val bytes: Long) : EmbeddingModelState
    data object Ready : EmbeddingModelState
    data class Failed(val message: String) : EmbeddingModelState
}

internal class EmbeddingModelStore internal constructor(context: Context) {
    private val directory = com.locusable.admh.data.AppStorage.directory(context, "models/embedding")
    val model = File(directory, "model.onnx")
    val tokenizer = File(directory, "sentencepiece.model")
    private val marker = File(directory, "verified-v1")
    @Volatile private var installedVersion = if (marker.isFile) runCatching { marker.readText().trim() }.getOrNull() else null
    val updateAvailable: Boolean get() = !installedVersion.isNullOrBlank() && installedVersion != VERSION && state.value != EmbeddingModelState.Ready
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow<EmbeddingModelState>(
        if (installedVersion == VERSION && FILES.all { File(directory, it.name).length() == it.size })
            EmbeddingModelState.Ready else EmbeddingModelState.Missing
    )
    val state = mutableState.asStateFlow()
    private var job: Job? = null

    @Synchronized fun download() {
        if (job?.isActive == true || state.value == EmbeddingModelState.Ready) return
        mutableState.value = EmbeddingModelState.Downloading(0)
        job = scope.launch {
            try {
                check(directory.mkdirs() || directory.isDirectory) { "无法创建模型目录" }
                if (!updateAvailable) marker.delete()
                check(directory.usableSpace > SIZE + 16 * 1024 * 1024) { "请预留至少 140 MB 存储空间" }
                var completed = 0L
                for (spec in FILES) {
                    val target = File(directory, spec.name)
                    val partial = File(directory, spec.name + ".part")
                    val connection = (URL(spec.url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 30_000
                        readTimeout = 15_000
                        setRequestProperty("Accept-Encoding", "identity")
                    }
                    try {
                        check(connection.responseCode == 200) { "模型下载失败，请稍后重试" }
                        val digest = MessageDigest.getInstance("SHA-256")
                        var received = 0L
                        var reported = 0L
                        connection.inputStream.use { input ->
                            partial.outputStream().buffered().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    ensureActive()
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    received += count
                                    check(received <= spec.size) { "模型文件大小不符" }
                                    output.write(buffer, 0, count)
                                    digest.update(buffer, 0, count)
                                    if (received - reported >= 256 * 1024) {
                                        mutableState.value = EmbeddingModelState.Downloading(completed + received)
                                        reported = received
                                    }
                                }
                            }
                        }
                        check(received == spec.size && digest.digest().joinToString("") { "%02x".format(it) } == spec.sha256) {
                            "模型校验失败，请重试"
                        }
                        ensureActive()
                        check(partial.renameTo(target)) { "无法保存模型" }
                        completed += received
                    } finally {
                        connection.disconnect()
                        partial.delete()
                    }
                }
                ensureActive()
                marker.writeText(VERSION)
                installedVersion = VERSION
                mutableState.value = EmbeddingModelState.Ready
            } catch (error: CancellationException) {
                clearIncompleteFiles()
                mutableState.value = EmbeddingModelState.Missing
                throw error
            } catch (_: Exception) {
                clearIncompleteFiles()
                mutableState.value = EmbeddingModelState.Failed("未能下载完整模型，请检查网络和剩余空间后重试")
            }
        }
    }

private fun clearIncompleteFiles() {
    if (marker.isFile) return
    FILES.forEach {
        File(directory, it.name).delete()
        File(directory, it.name + ".part").delete()
    }
}

@Synchronized fun cancel() { job?.cancel() }

    @Synchronized fun remove() {
        if (job?.isActive == true) return
        mutableState.value = EmbeddingModelState.Missing
        job = scope.launch {
            SymbolMatcher.exclusive {
                marker.delete()
                installedVersion = null
                FILES.forEach { File(directory, it.name).delete() }
            }
        }
    }

    companion object {
        const val VERSION = "minilm-v1"
        const val SIZE = 123_377_177L
        private data class RemoteFile(val name: String, val size: Long, val sha256: String, val url: String)
        private val FILES = listOf(
            RemoteFile("model.onnx", 118_308_126L, "66fc00f5f29afcaff34092e1bdd20008ca3918265a82fb9695a551e510cc4ebc",
                "https://huggingface.co/Xenova/paraphrase-multilingual-MiniLM-L12-v2/resolve/2c4055b12046f11709e9df2c122e59ffbdc2f900/onnx/model_quantized.onnx"),
            RemoteFile("sentencepiece.model", 5_069_051L, "cfc8146abe2a0488e9e2a0c56de7952f7c11ab059eca145a0a727afce0db2865",
                "https://huggingface.co/sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2/resolve/e8f8c211226b894fcb81acc59f3b34ba3efd5f42/sentencepiece.bpe.model")
        )
        @Volatile private var instance: EmbeddingModelStore? = null
        fun get(context: Context): EmbeddingModelStore = instance ?: synchronized(this) {
            instance ?: EmbeddingModelStore(context.applicationContext).also { instance = it }
        }
    }
}
