package com.locusable.cuip.ui.settings

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.locusable.cuip.R
import com.locusable.cuip.ai.AiConfig
import com.locusable.cuip.ai.AiProfile
import com.locusable.cuip.ai.AiSettings
import com.locusable.cuip.ai.ResponsesClient
import com.locusable.cuip.ai.SystemOneClient
import com.locusable.cuip.appText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class AiSettingsViewModel(application: Application) : AndroidViewModel(application) {
    var baseUrl by mutableStateOf("")
    var apiKey by mutableStateOf("")
    var model by mutableStateOf("")
    var thinkingEnabled by mutableStateOf(false)
    var verified by mutableStateOf(false)
    private var revision = 0L
    var loading by mutableStateOf(true)
    var action by mutableStateOf<String?>(null)
    var message by mutableStateOf<String?>(null)
    var failed by mutableStateOf(false)
    private var profile: AiProfile? = null

    fun initialize(value: AiProfile) {
        if (profile != null) return
        profile = value
        baseUrl = value.defaultUrl
        viewModelScope.launch {
            try {
                val config = AiSettings.load(getApplication(), value)
                baseUrl = editableAiBaseUrl(runCatching { config.endpoint(value) }.getOrDefault(config.baseUrl), value); model = config.model; apiKey = config.apiKey; verified = config.verified; thinkingEnabled = config.thinkingEnabled
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { failed = true; message = appText(R.string.config_load_error) }
            finally { loading = false }
        }
    }

    fun edit(url: String = baseUrl, key: String = apiKey, name: String = model, thinking: Boolean = thinkingEnabled) {
        if (loading || action != null || (url == baseUrl && key == apiKey && name == model && thinking == thinkingEnabled)) return
        val current = profile ?: return
        baseUrl = editableAiBaseUrl(url, current); apiKey = key; model = name
        thinkingEnabled = current == AiProfile.GENERAL && AiConfig(baseUrl).supportsThinking && thinking
        verified = false
        message = null
        failed = false
        val version = ++revision
        val write = AiSettings.persist(getApplication(), AiConfig(aiUrlWithSuffix(baseUrl, current), apiKey, model, thinkingEnabled = thinkingEnabled), current)
        viewModelScope.launch {
            try { write.await() }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) {
                if (version == revision) { failed = true; message = appText(R.string.autosave_error) }
            }
        }
    }

    fun verify() {
        if (loading || action != null) return
        val current = profile ?: return
        val config = AiConfig(aiUrlWithSuffix(baseUrl, current), apiKey, model, thinkingEnabled = thinkingEnabled)
        verified = false
        action = appText(R.string.verifying)
        message = null
        failed = false
        val write = AiSettings.persist(getApplication(), config, current)
        viewModelScope.launch {
            try {
                write.await()
                config.validate(current)
                if (current == AiProfile.JEV) SystemOneClient.testConnection(config) else ResponsesClient.testConnection(config)
                AiSettings.persist(getApplication(), AiConfig(config.baseUrl, config.apiKey, config.model, verified = true, thinkingEnabled = config.thinkingEnabled), current).await()
                verified = true
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                failed = true
                message = ResponsesClient.userMessage(error)
            } finally { action = null }
        }
    }

}
