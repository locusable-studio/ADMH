package com.locusable.admh.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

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
    private const val ALIAS = "admh.ai.settings"
    private val lock = Any()
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (store.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    internal suspend fun archiveUnreadable(context: Context, profile: AiProfile) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            check(pendingWrites.get()==0)
            val file=AtomicFile(File(context.noBackupFilesDir,profile.fileName))
            try {
                read(file)
            } catch (_: javax.crypto.AEADBadTagException) {
                val backup=File(context.noBackupFilesDir,profile.fileName+"."+java.util.UUID.randomUUID()+".bak")
                check(file.baseFile.renameTo(backup))
                changes.update { it+1 }
            }
        }
    }

    private fun read(file: AtomicFile): JSONObject? {
        if (!file.baseFile.exists()) return null
        val bytes = file.readFully()
        require(bytes.size > 12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        return JSONObject(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8))
    }

    private fun JSONObject.config(): AiConfig {
        val baseUrl = getString("baseUrl")
        val provider = AiProvider.entries.firstOrNull { it.name == optString("provider") } ?: AiProvider.fromBaseUrl(baseUrl)
        return AiConfig(baseUrl, getString("apiKey"), getString("model"), optBoolean("verified", false), provider, optString("credentialScope"))
    }

    private fun AiConfig.toJson() = JSONObject()
        .put("baseUrl", baseUrl).put("apiKey", apiKey).put("model", model).put("verified", verified).put("provider", provider.name)
        .put("credentialScope", credentialScope)

    suspend fun load(context: Context, profile: AiProfile = AiProfile.GENERAL): AiConfig = withContext(Dispatchers.IO) {
        synchronized(lock) {
            read(AtomicFile(File(context.noBackupFilesDir, profile.fileName)))?.config()
                ?: AiConfig(baseUrl = profile.defaultUrl)
        }
    }

    internal suspend fun loadProvider(context: Context, profile: AiProfile, provider: AiProvider): AiConfig =
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                val saved = read(AtomicFile(File(context.noBackupFilesDir, profile.fileName)))
                saved?.optJSONObject("providers")?.optJSONObject(provider.name)?.config()
                    ?: AiConfig(provider.baseUrl, "", "", false, provider)
            }
        }

    suspend fun save(context: Context, config: AiConfig, profile: AiProfile = AiProfile.GENERAL) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val file = AtomicFile(File(context.noBackupFilesDir, profile.fileName))
            val existing = read(file)
            val providers = existing?.optJSONObject("providers") ?: JSONObject()
            existing?.config()?.let { previous -> providers.put(previous.provider.name, previous.toJson()) }
            providers.put(config.provider.name, config.toJson())
            val json = config.toJson().put("providers", providers)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val bytes = cipher.iv + cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
            val output = file.startWrite()
            try { output.write(bytes); file.finishWrite(output); changes.update { it + 1 } }
            catch (error: Throwable) { file.failWrite(output); throw error }
        }
    }
}
