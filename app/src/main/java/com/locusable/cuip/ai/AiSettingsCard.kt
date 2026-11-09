package com.locusable.cuip.ai

import com.locusable.cuip.appText
import com.locusable.cuip.R

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun editableAiBaseUrl(value: String, profile: AiProfile): String {
    val endpoint = "/${profile.endpointPath}"
    val trimmed = value.trimEnd('/')
    return if (trimmed.endsWith(endpoint)) trimmed.removeSuffix(endpoint) else value
}

internal fun aiUrlWithSuffix(baseUrl: String, profile: AiProfile): String =
    editableAiBaseUrl(baseUrl.trim(), profile).trimEnd('/') + "/${profile.endpointPath}"

internal class AiEditor(application: Application) : AndroidViewModel(application) {
    var baseUrl by mutableStateOf("")
    var apiKey by mutableStateOf("")
    var model by mutableStateOf("")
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
                baseUrl = editableAiBaseUrl(runCatching { config.endpoint(value) }.getOrDefault(config.baseUrl), value); model = config.model; apiKey = config.apiKey; verified = config.verified
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { failed = true; message = appText(R.string.config_load_error) }
            finally { loading = false }
        }
    }

fun edit(url: String = baseUrl, key: String = apiKey, name: String = model) {
    if (loading || action != null || (url == baseUrl && key == apiKey && name == model)) return
    val current = profile ?: return
    baseUrl = editableAiBaseUrl(url, current); apiKey = key; model = name
    verified = false
    message = null
    failed = false
    val version = ++revision
    val write = AiSettings.persist(getApplication(), AiConfig(aiUrlWithSuffix(baseUrl, current), apiKey, model), current)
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
    val config = AiConfig(aiUrlWithSuffix(baseUrl, current), apiKey, model)
    verified = false
    action = appText(R.string.verifying)
    message = null
    failed = false
    val write = AiSettings.persist(getApplication(), config, current)
    viewModelScope.launch {
        try {
            write.await()
            config.validate(current)
            if (current == AiProfile.JEV) JevClient.testConnection(config) else ResponsesClient.testConnection(config)
            AiSettings.persist(getApplication(), AiConfig(config.baseUrl, config.apiKey, config.model, verified = true), current).await()
            verified = true
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            failed = true
            message = ResponsesClient.userMessage(error)
        } finally { action = null }
    }
}

}

@Composable
internal fun AiSettingsCard(profile: AiProfile = AiProfile.GENERAL, continueLabel: String? = null, onContinue: (() -> Unit)? = null) {
    val activity = LocalActivity.current as ComponentActivity
    val editor = remember(activity, profile) {
        ViewModelProvider(activity)["ai-editor-${profile.name}", AiEditor::class.java].also { it.initialize(profile) }
    }
    val focus = LocalFocusManager.current
    val enabled = !editor.loading && editor.action == null
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.colorScheme.surface,
        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
        disabledContainerColor = MaterialTheme.colorScheme.surface,
        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant)
    val complete = editor.baseUrl.isNotBlank() && editor.model.isNotBlank() && editor.apiKey.isNotBlank()
    val continueReady = editor.verified && onContinue != null
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {

        OutlinedTextField(value = editor.baseUrl, onValueChange = { editor.edit(url = it) },
            label = { Text(appText(R.string.base_url)) }, singleLine = true, enabled = enabled,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            colors = fieldColors,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next, autoCorrectEnabled = false),
            suffix = { Text("/${profile.endpointPath}") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = editor.model, onValueChange = { editor.edit(name = it) },
            label = { Text(appText(R.string.model_name)) }, singleLine = true, enabled = enabled,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            colors = fieldColors,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = editor.apiKey, onValueChange = { editor.edit(key = it) },
            label = { Text(appText(R.string.api_key)) }, singleLine = true, enabled = enabled,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            colors = fieldColors,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            modifier = Modifier.fillMaxWidth())
        val status = editor.action ?: editor.message ?: if (editor.verified) appText(R.string.verified) else appText(R.string.unverified)
        Surface(shape = MaterialTheme.shapes.medium,
            color = if (editor.failed && editor.action == null) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh) {
            Text(com.locusable.cuip.localizedMessage(status), Modifier.fillMaxWidth().padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium,
                color = if (editor.failed && editor.action == null) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface)
        }
        Button(onClick = {
            focus.clearFocus()
            if (continueReady) onContinue?.invoke() else editor.verify()
        }, enabled = enabled && complete, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            if (editor.action != null) {
                CircularProgressIndicator(Modifier.size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text(if (editor.loading) appText(R.string.loading_config) else editor.action ?: if (continueReady) continueLabel ?: appText(R.string.continue_action) else appText(R.string.verify))
        }

    }
}
