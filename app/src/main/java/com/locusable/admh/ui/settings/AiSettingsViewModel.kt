package com.locusable.admh.ui.settings

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.locusable.admh.R
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiHttpException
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
    var unreadable by mutableStateOf(false)
        private set
    var failure by mutableStateOf<String?>(null)
        private set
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
            catch (_: javax.crypto.AEADBadTagException) { unreadable=true }
            catch (_: Exception) { failure = appText(R.string.model_config_failed) }
            finally { loading = false }
        }
    }

    fun reconfigure() {
        val current=profile ?: return
        if (!unreadable || loading || action!=null) return
        loading=true
        failure = null
        viewModelScope.launch {
            try {
                AiSettings.archiveUnreadable(getApplication(),current)
                show(AiSettings.load(getApplication(),current))
                unreadable=false
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failure = appText(R.string.model_config_failed) }
            finally { loading=false }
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
        if (unreadable || loading || action != null || provider == target) return
        loading = true
        failure = null
        ++revision
        viewModelScope.launch {
            try {
                val config = AiSettings.loadProvider(getApplication(), current, target)
                AiSettings.persist(getApplication(), config, current).await()
                show(config)
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { failure = appText(R.string.model_config_failed) }
            finally { loading = false }
        }
    }

    fun edit(url: String = baseUrl, key: String = apiKey, name: String = model) {
        if (unreadable || loading || action != null || (url == baseUrl && key == apiKey && name == model)) return
        val current = profile ?: return
        val nextKey = if (provider == AiProvider.CUSTOM && url != baseUrl && !sameServiceOrigin(baseUrl, url)) "" else key
        if (provider == AiProvider.CUSTOM && nextKey.trim() != apiKey.trim()) credentialScope = ""
        baseUrl = url
        apiKey = nextKey
        model = name
        verified = false
        failure = null
        val version = ++revision
        val write = AiSettings.persist(getApplication(), currentConfig(), current)
        viewModelScope.launch {
            try { write.await() }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) {
                if (version == revision) failure = appText(R.string.model_config_failed)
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
        if (unreadable || loading || action != null) return
        val current = profile ?: return
        val config = currentConfig()
        action = appText(R.string.verifying)
        failure = null
        viewModelScope.launch {
            try {
                try { config.validate(current) }
                catch (_: IllegalArgumentException) {
                    failure = appText(R.string.model_input_error)
                    return@launch
                }
                try { ResponsesClient.testConnection(config) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    failure = connectionFailure(e)
                    if (verified && e is AiHttpException && e.status in listOf(401, 403)) {
                        verified = false
                        AiSettings.persist(getApplication(), config, current).await()
                    }
                    return@launch
                }
                AiSettings.persist(getApplication(),
                    AiConfig(config.baseUrl, config.apiKey, config.model, true, config.provider, config.credentialScope), current).await()
                verified = true
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failure = appText(R.string.model_config_failed) }
            finally { action = null }
        }
    }

}

internal fun connectionFailure(error: Exception): String = when (error) {
    is AiHttpException -> when (error.status) {
        401 -> appText(R.string.model_auth_error)
        403 -> appText(R.string.model_permission_error)
        404 -> appText(R.string.model_endpoint_error)
        429 -> appText(R.string.model_quota_error)
        else -> appText(R.string.model_http_error, error.status)
    }
    is java.net.SocketTimeoutException -> appText(R.string.model_timeout_error)
    is javax.net.ssl.SSLException -> appText(R.string.model_tls_error)
    is java.io.IOException -> appText(R.string.model_network_error)
    else -> appText(R.string.model_protocol_error)
}
