package com.locusable.cuip.ai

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
                baseUrl = config.baseUrl; model = config.model; apiKey = config.apiKey; verified = config.verified
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { failed = true; message = "无法读取配置，请重新填写" }
            finally { loading = false }
        }
    }

fun edit(url: String = baseUrl, key: String = apiKey, name: String = model) {
    if (loading || action != null || (url == baseUrl && key == apiKey && name == model)) return
    baseUrl = url; apiKey = key; model = name
    verified = false
    message = null
    failed = false
    val version = ++revision
    val write = AiSettings.persist(getApplication(), AiConfig(baseUrl, apiKey, model), profile ?: return)
    viewModelScope.launch {
        try { write.await() }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) {
            if (version == revision) { failed = true; message = "自动保存失败，请重新输入" }
        }
    }
}

fun verify() {
    if (loading || action != null) return
    val current = profile ?: return
    val config = AiConfig(baseUrl, apiKey, model)
    verified = false
    action = "正在验证"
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
internal fun AiSettingsCard(profile: AiProfile = AiProfile.GENERAL) {
    val activity = LocalActivity.current as ComponentActivity
    val editor = remember(activity, profile) {
        ViewModelProvider(activity)["ai-editor-${profile.name}", AiEditor::class.java].also { it.initialize(profile) }
    }
    val focus = LocalFocusManager.current
    val enabled = !editor.loading && editor.action == null
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Text(if (profile == AiProfile.GENERAL) "配置用于语言理解与信息提取的 AI 服务。" else "配置用于分类与决策的 AI 服务。", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(value = editor.baseUrl, onValueChange = { editor.edit(url = it) },
            label = { Text("服务地址") }, singleLine = true, enabled = enabled,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next, autoCorrectEnabled = false),
            supportingText = { Text("填写到 /v1，接口路径自动补全") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = editor.model, onValueChange = { editor.edit(name = it) },
            label = { Text("模型名称") }, singleLine = true, enabled = enabled,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = editor.apiKey, onValueChange = { editor.edit(key = it) },
            label = { Text("API 密钥") }, singleLine = true, enabled = enabled,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            supportingText = { Text("加密保存，不显示完整密钥") }, modifier = Modifier.fillMaxWidth())
        val status = editor.action ?: editor.message ?: if (editor.verified) "已验证" else "未验证"
        if (status != null) Surface(shape = MaterialTheme.shapes.medium,
            color = if (editor.failed && editor.action == null) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh) {
            Text(status, Modifier.fillMaxWidth().padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium,
                color = if (editor.failed && editor.action == null) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface)
        }
        Button(onClick = { focus.clearFocus(); editor.verify() }, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("验证") }
        Text("输入后自动保存。验证会向服务发送测试请求。", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
