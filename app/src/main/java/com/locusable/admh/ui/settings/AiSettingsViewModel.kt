package com.locusable.admh.ui.settings

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.locusable.admh.R
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.AiProvider
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.ai.sameServiceOrigin
import com.locusable.admh.appText
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class AiSettingsViewModel(application: Application) : AndroidViewModel(application) {
    var baseUrl by mutableStateOf("")
        private set
    var provider by mutableStateOf(AiProvider.OPENAI)
        private set
    var apiKey by mutableStateOf("")
    var model by mutableStateOf("")
    var verified by mutableStateOf(false)
    private var revision = 0L
    private var credentialScope = ""
    var loading by mutableStateOf(true)
    var action by mutableStateOf<String?>(null)
    var failed by mutableStateOf(false)
    private var profile: AiProfile? = null

    fun initialize(value: AiProfile) {
        if (profile != null) return
        profile = value
        baseUrl = value.defaultUrl
        viewModelScope.launch {
            try {
                val config = AiSettings.load(getApplication(), value)
                show(config)
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { failed = true }
            finally { loading = false }
        }
    }

    private fun show(config: AiConfig) {
        provider = config.provider
        baseUrl = config.baseUrl
        model = config.model
        apiKey = config.apiKey
        credentialScope = config.credentialScope
        verified = config.verified
    }

    fun selectProvider(target: AiProvider) {
        val current = profile ?: return
        if (loading || action != null || provider == target) return
        loading = true
        failed = false
        ++revision
        viewModelScope.launch {
            try {
                val config = AiSettings.loadProvider(getApplication(), current, target)
                AiSettings.persist(getApplication(), config, current).await()
                show(config)
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { failed = true }
            finally { loading = false }
        }
    }

    fun edit(url: String = baseUrl, key: String = apiKey, name: String = model) {
        if (loading || action != null || (url == baseUrl && key == apiKey && name == model)) return
        val current = profile ?: return
        val nextKey = if (provider == AiProvider.CUSTOM && url != baseUrl && !sameServiceOrigin(baseUrl, url)) "" else key
        if (provider == AiProvider.CUSTOM && nextKey.trim() != apiKey.trim()) credentialScope = ""
        baseUrl = url
        apiKey = nextKey
        model = name
        verified = false
        failed = false
        val version = ++revision
        val write = AiSettings.persist(getApplication(), currentConfig(), current)
        viewModelScope.launch {
            try { write.await() }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) {
                if (version == revision) failed = true
            }
        }
    }

    private fun currentConfig(): AiConfig {
        if (provider == AiProvider.CUSTOM && apiKey.isNotBlank() && credentialScope.isEmpty()) {
            credentialScope = UUID.randomUUID().toString()
        }
        return AiConfig(baseUrl, apiKey, model, false, provider, credentialScope)
    }

    fun verify() {
        if (loading || action != null) return
        val current = profile ?: return
        val config = currentConfig()
        verified = false
        action = appText(R.string.verifying)
        failed = false
        val write = AiSettings.persist(getApplication(), config, current)
        viewModelScope.launch {
            try {
                write.await()
                config.validate(current)
                ResponsesClient.testConnection(config)
                AiSettings.persist(getApplication(),
                    AiConfig(config.baseUrl, config.apiKey, config.model, true, config.provider, config.credentialScope), current).await()
                verified = true
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                android.util.Log.w("AdmhAiSettings", "Verification failed: ${error.javaClass.simpleName}")
                failed = true
            } finally { action = null }
        }
    }

}
