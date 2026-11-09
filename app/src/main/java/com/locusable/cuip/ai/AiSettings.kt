package com.locusable.cuip.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class AiProfile(val fileName: String, val title: String, val defaultUrl: String, val endpointPath: String) {
    GENERAL("ai-settings.enc", "通用模型", "https://api.openai.com/v1", "responses"),
    JEV("jev-settings.enc", "决策模型", "https://api.typesafe.ai/v1", "systemone")
}

class AiConfig(val baseUrl: String = "https://api.openai.com/v1", val apiKey: String = "", val model: String = "", val verified: Boolean = false) {
    fun endpoint(profile: AiProfile = AiProfile.GENERAL): String {
        val uri = try { URI(baseUrl.trim()) } catch (_: Exception) { throw IllegalArgumentException("服务地址格式不正确") }
        require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.query == null && uri.fragment == null) { "请输入不含账号、查询参数的 HTTPS 服务地址" }
        val base = baseUrl.trim().trimEnd('/')
        return when {
            uri.path.trimEnd('/').endsWith("/${profile.endpointPath}") -> base
            uri.path.isNullOrBlank() || uri.path == "/" -> "$base/v1/${profile.endpointPath}"
            else -> "$base/${profile.endpointPath}"
        }
    }
    fun validate(profile: AiProfile = AiProfile.GENERAL) {
        endpoint(profile)
        require(apiKey.isNotBlank() && apiKey.none { it == '\r' || it == '\n' }) { "请填写有效的 API 密钥" }
        require(model.isNotBlank()) { "请填写模型名称" }
    }
}

object AiSettings {
private data class Write(val context: Context, val config: AiConfig, val profile: AiProfile,
    val done: kotlinx.coroutines.CompletableDeferred<Unit>)
private val pendingWrites = java.util.concurrent.atomic.AtomicInteger()
private val writes = kotlinx.coroutines.channels.Channel<Write>(kotlinx.coroutines.channels.Channel.UNLIMITED)
private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
init {
    scope.launch {
        for (write in writes) {
            val result = try {
                Result.success(save(write.context, write.config, write.profile))
            } catch (error: Exception) {
                Result.failure(error)
            } finally {
                pendingWrites.decrementAndGet()
                changes.update { it + 1 }
            }
            result.fold(write.done::complete, write.done::completeExceptionally)
        }
    }
}
fun persist(context: Context, config: AiConfig, profile: AiProfile): kotlinx.coroutines.Deferred<Unit> {
    val done = kotlinx.coroutines.CompletableDeferred<Unit>()
    pendingWrites.incrementAndGet()
    check(writes.trySend(Write(context.applicationContext, config, profile, done)).isSuccess)
    return done
}
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
suspend fun ready(context: Context): Boolean {
    if (pendingWrites.get() != 0) return false
    val version = changes.value
    return try {
        val configs = AiProfile.entries.map { it to load(context, it) }
        configs.all { (profile, config) ->
            config.verified && runCatching { config.validate(profile) }.isSuccess
        } && pendingWrites.get() == 0 && changes.value == version
    } catch (error: kotlinx.coroutines.CancellationException) { throw error }
    catch (_: Exception) { false }
}
    private const val ALIAS = "cuip.ai.settings"
    private val lock = Any()
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (store.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    suspend fun load(context: Context, profile: AiProfile = AiProfile.GENERAL): AiConfig = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val file = AtomicFile(File(context.noBackupFilesDir, profile.fileName))
            if (!file.baseFile.exists()) return@synchronized AiConfig(baseUrl = profile.defaultUrl)
            val bytes = file.readFully()
            require(bytes.size > 12)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            val json = JSONObject(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8))
            AiConfig(json.getString("baseUrl"), json.getString("apiKey"), json.getString("model"), json.optBoolean("verified", false))
        }
    }
    suspend fun save(context: Context, config: AiConfig, profile: AiProfile = AiProfile.GENERAL) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val json = JSONObject().put("baseUrl", config.baseUrl).put("apiKey", config.apiKey).put("model", config.model).put("verified", config.verified)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val bytes = cipher.iv + cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
            val file = AtomicFile(File(context.noBackupFilesDir, profile.fileName))
            val output = file.startWrite()
            try { output.write(bytes); file.finishWrite(output); changes.update { it + 1 } }
            catch (error: Throwable) { file.failWrite(output); throw error }
        }
    }
}
