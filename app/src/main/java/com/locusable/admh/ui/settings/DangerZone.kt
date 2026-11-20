package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.capture.AmbientChunk
import com.locusable.admh.data.settings.AmbientAudioPreferences
import com.locusable.admh.data.settings.FullAccessPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun DangerZone() {
    val context = LocalContext.current
    var fullAccess by remember(context) { mutableStateOf(FullAccessPreferences.enabled(context)) }
    var deleteOriginalAudio by remember(context) {
        mutableStateOf(AmbientAudioPreferences.deleteAfterTranscription(context))
    }
    val scope = rememberCoroutineScope()
    var updatingAudioRetention by remember { mutableStateOf(false) }
    Column {
        Text(appText(R.string.settings_danger_zone),
            modifier = Modifier.padding(start = 16.dp, bottom = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.error)
        SettingsGroup {
            OptionSwitch(appText(R.string.full_access), appText(R.string.full_access_hint), fullAccess) {
                FullAccessPreferences.setEnabled(context, it)
                fullAccess = it
            }
            OptionSwitch(appText(R.string.delete_original_audio), appText(R.string.delete_original_audio_hint),
                deleteOriginalAudio, enabled = !updatingAudioRetention) { enabled ->
                deleteOriginalAudio = enabled
                updatingAudioRetention = true
                scope.launch {
                    try {
                        AmbientChunk.setDeleteAfterTranscription(context, enabled)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        deleteOriginalAudio = AmbientAudioPreferences.deleteAfterTranscription(context)
                        android.widget.Toast.makeText(context, appText(R.string.audio_retention_update_failed), android.widget.Toast.LENGTH_SHORT).show()
                    } finally {
                        updatingAudioRetention = false
                    }
                }
            }
        }
    }
}
