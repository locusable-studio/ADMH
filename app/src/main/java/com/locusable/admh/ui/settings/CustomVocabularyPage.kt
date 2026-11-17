package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.settings.CustomVocabulary
import com.locusable.admh.ui.components.AppTextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun CustomVocabularyPage(padding: PaddingValues) {
    val context = LocalContext.current
    var saved by remember { mutableStateOf(CustomVocabulary.load(context)) }
    var text by rememberSaveable { mutableStateOf(saved) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val valid = remember(text) { CustomVocabulary.valid(text) }
    Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(padding),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsPageTitle(appText(R.string.custom_vocabulary))
        com.locusable.admh.ui.components.AppSupportingText(appText(R.string.custom_vocabulary_hint))
        AppTextField(text, { if (it.length <= 20_000) { text = it; failed = false } }, Modifier.fillMaxWidth(),
            enabled = !saving, placeholder = { Text(appText(R.string.custom_vocabulary_placeholder)) }, maxLines = 12)
        if (!valid) Text(appText(R.string.custom_vocabulary_invalid), color = MaterialTheme.colorScheme.error)
        if (failed) Text(appText(R.string.custom_vocabulary_failed), color = MaterialTheme.colorScheme.error)
        Button(onClick = {
            val draft = text
            saving = true
            scope.launch {
                try {
                    val success = withContext(Dispatchers.IO) { CustomVocabulary.save(context, draft) }
                    failed = !success
                    if (success) { saved = CustomVocabulary.load(context); text = saved }
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { failed = true }
                finally { saving = false }
            }
        }, enabled = valid && text != saved && !saving, modifier = Modifier.fillMaxWidth()) {
            Text(appText(R.string.save))
        }
    }
}
