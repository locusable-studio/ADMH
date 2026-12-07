package com.locusable.admh.speech

import android.content.Context
import com.locusable.admh.R
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.ModelDownload
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface ModelState {
    data object Missing : ModelState
    data class Downloading(val bytes: Long) : ModelState
    data object Verifying : ModelState
    data object Ready : ModelState
    data class Failed(val message: String) : ModelState
}

class SpeechModelStore private constructor(context: Context) {
    internal val applicationContext = context.applicationContext
    private val directory = AppStorage.path(context, "models/speech")
    val model = File(directory, "model.int8.onnx")
    val tokens = File(directory, "tokens.txt")
    private val marker = File(directory, "version")
    @Volatile private var installedVersion = if (marker.isFile) runCatching { marker.readText().trim() }.getOrNull()
        else null
    val updateAvailable: Boolean get() = installedVersion != null && installedVersion != VERSION && state.value != ModelState.Ready
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow<ModelState>(
        if (installedVersion == VERSION && FILES.all { File(directory, it.name).length() == it.size })
            ModelState.Ready else ModelState.Missing
    )
    val state = mutableState.asStateFlow()
    private var job: Job? = null

    @Synchronized
    fun download() {
        if (job?.isActive == true || mutableState.value == ModelState.Ready) return
        mutableState.value = ModelState.Downloading(0)
        job = scope.launch {
            try {
                ModelDownload.requireDirectory(directory)
                var completed = 0L
                for (spec in FILES) {
                    val target = File(directory, spec.name)
                    if (!updateAvailable && target.length() == spec.size) {
                        completed += spec.size
                        continue
                    }
                    ModelDownload.requireSpace(directory, spec.size + 32L * 1024 * 1024, R.string.speech_space_error)
                    val url = "$BASE_URL/resolve/${spec.revision}/${spec.name}"
                    ModelDownload.file(url, target, spec.size, spec.sha256, readTimeout = 30_000,
                        onVerifying = { mutableState.value = ModelState.Verifying }) { received ->
                        mutableState.value = ModelState.Downloading(completed + received)
                    }
                    completed += spec.size
                }
                ModelDownload.writeVersion(marker, VERSION)
                installedVersion = VERSION
                mutableState.value = ModelState.Ready
            } catch (error: CancellationException) {
                mutableState.value = ModelState.Missing
                throw error
            } catch (error: Exception) {
                mutableState.value = ModelState.Failed(ModelDownload.message("SenseVoice", error))
            }
        }
    }

@Synchronized fun cancel() { job?.cancel() }

@Synchronized
fun remove() {
    if (job?.isActive == true || mutableState.value != ModelState.Ready) return
    mutableState.value = ModelState.Missing
    job = scope.launch {
        try {
            SenseVoiceEngine.withRecognizerReleased {
                FILES.forEach { spec ->
                    val file = File(directory, spec.name)
                    check(!file.exists() || file.delete()) { "无法移除语音模型，请重试" }
                }
                check(!marker.exists() || marker.delete())
                installedVersion = null
            }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { mutableState.value = ModelState.Failed("无法移除语音模型，请重试") }
    }
}

    companion object {
        const val VERSION = "sensevoice-2024-07-17"
        const val SIZE = 239_549_735L
        private const val BASE_URL = "https://modelscope.cn/models/WEAAEW/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17"
        private data class ModelFile(val name: String, val size: Long, val sha256: String, val revision: String)
        private val FILES = listOf(
            ModelFile("model.int8.onnx", 239_233_841L, "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51", "860e3f03644fb4d979bfd93c4ef345c93c0feaf8"),
            ModelFile("tokens.txt", 315_894L, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc", "6652fb804909a130d070d533690dd578e983784d")
        )
        @Volatile private var instance: SpeechModelStore? = null
        fun get(context: Context): SpeechModelStore = instance ?: synchronized(this) {
            instance ?: SpeechModelStore(context.applicationContext).also { instance = it }
        }
    }
}
