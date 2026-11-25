package com.locusable.admh.symbols

import android.content.Context
import com.locusable.admh.R
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.ModelDownload
import java.io.File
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
    private val directory = AppStorage.path(context, "models/embedding")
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
                ModelDownload.requireDirectory(directory)
                if (!updateAvailable) marker.delete()
                ModelDownload.requireSpace(directory, SIZE + 16 * 1024 * 1024, R.string.embedding_space_error)
                var completed = 0L
                for (spec in FILES) {
                    val target = File(directory, spec.name)
                    ModelDownload.file(spec.url, target, spec.size, spec.sha256, readTimeout = 15_000) { received ->
                        mutableState.value = EmbeddingModelState.Downloading(completed + received)
                    }
                    completed += spec.size
                }
                ensureActive()
                ModelDownload.writeVersion(marker, VERSION)
                installedVersion = VERSION
                mutableState.value = EmbeddingModelState.Ready
            } catch (error: CancellationException) {
                clearIncompleteFiles()
                mutableState.value = EmbeddingModelState.Missing
                throw error
            } catch (error: Exception) {
                clearIncompleteFiles()
                mutableState.value = EmbeddingModelState.Failed(ModelDownload.message("MiniLM", error))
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
