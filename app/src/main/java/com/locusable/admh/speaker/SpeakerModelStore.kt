package com.locusable.admh.speaker

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal sealed interface SpeakerModelState {
    data object Missing : SpeakerModelState
    data class Downloading(val bytes: Long) : SpeakerModelState
    data object Ready : SpeakerModelState
    data class Failed(val message: String) : SpeakerModelState
}

internal class SpeakerModelStore internal constructor(context: Context) {
    private val directory = com.locusable.admh.data.AppStorage.directory(context, "models/speaker")
    val model = File(directory, "model.onnx")
    val segmentation = File(directory, "segmentation.onnx")
    private val marker = File(directory, "verified-v1")
    @Volatile private var installedVersion = if (marker.isFile) runCatching { marker.readText().trim() }.getOrNull() else null
    val updateAvailable: Boolean get() = !installedVersion.isNullOrBlank() && installedVersion != VERSION && state.value != SpeakerModelState.Ready
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow<SpeakerModelState>(
        if (installedVersion == VERSION && FILES.all { File(directory, it.name).length() == it.size })
            SpeakerModelState.Ready else SpeakerModelState.Missing
    )
    val state = mutableState.asStateFlow()
    private var job: Job? = null

    @Synchronized fun download() {
        if (job?.isActive == true || state.value == SpeakerModelState.Ready) return
        mutableState.value = SpeakerModelState.Downloading(0)
        job = scope.launch {
            try {
                check(directory.mkdirs() || directory.isDirectory) { "无法创建模型目录" }
                if (!updateAvailable) marker.delete()
                check(directory.usableSpace > SIZE + 16 * 1024 * 1024) { "请预留至少 52 MB 存储空间" }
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
                                        mutableState.value = SpeakerModelState.Downloading(completed + received)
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
                mutableState.value = SpeakerModelState.Ready
            } catch (error: CancellationException) {
                clearIncompleteFiles()
                mutableState.value = SpeakerModelState.Missing
                throw error
            } catch (_: Exception) {
                clearIncompleteFiles()
                mutableState.value = SpeakerModelState.Failed(com.locusable.admh.appText(com.locusable.admh.R.string.speaker_download_failed))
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

    companion object {
        const val VERSION = "campplus-zh-en-v1"
        const val SIZE = 34_274_077L
        private data class RemoteFile(val name: String, val size: Long, val sha256: String, val url: String)
        private val FILES = listOf(
            RemoteFile("model.onnx", 28_281_164L, "aa3cfc16963a10586a9393f5035d6d6b57e98d358b347f80c2a30bf4f00ceba2",
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx"),
            RemoteFile("segmentation.onnx", 5_992_913L, "220ad67ca923bef2fa91f2390c786097bf305bceb5e261d4af67b38e938e1079",
                "https://huggingface.co/csukuangfj/sherpa-onnx-pyannote-segmentation-3-0/resolve/9403a6902bb58e3d5ae8c7e77c3422de279db2e0/model.onnx")
        )
        @Volatile
 private var instance: SpeakerModelStore? = null
        fun get(context: Context): SpeakerModelStore = instance ?: synchronized(this) {
            instance ?: SpeakerModelStore(context.applicationContext).also { instance = it }
        }
    }
}
