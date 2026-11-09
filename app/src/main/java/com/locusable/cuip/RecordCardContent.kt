package com.locusable.cuip

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.locusable.cuip.speech.SavedRecording

@Composable
internal fun recordContainerColor(category: String, colorIndex: Int = 6) =
    customRecordColor(com.locusable.cuip.speech.resolvedRecordColor(colorIndex, category))

@Composable
internal fun recordForegroundColor(category: String, colorIndex: Int = 6) =
    customRecordForeground(com.locusable.cuip.speech.resolvedRecordColor(colorIndex, category))

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecordCardContent(
    record: SavedRecording,
    playingId: String?,
    playbackPosition: Int,
    playbackLoading: Boolean,
    onPlay: (SavedRecording) -> Unit,
    onArchive: (SavedRecording) -> Unit,
    playbackEnabled: Boolean = true,
    archiveEnabled: Boolean = true,
    playbackError: Boolean = false,
    showColors: Boolean = false,
    playbackPaused: Boolean = false,
    onSetColor: (suspend (String, Int) -> Boolean)? = null
) {
    val scope = rememberCoroutineScope()
    var savingColor by remember(record.id) { mutableStateOf(false) }
    var colorError by remember(record.id) { mutableStateOf(false) }
    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RecordContent(record)
        if (showColors && !record.archived) {
            RecordColorPicker(record.category, record.colorIndex, !savingColor && onSetColor != null) { color ->
                if (!savingColor && onSetColor != null) {
                    savingColor = true
                    colorError = false
                    scope.launch {
                        try { colorError = !onSetColor(record.id, color) }
                        catch (error: CancellationException) { throw error }
                        catch (_: Exception) { colorError = true }
                        finally { savingColor = false }
                    }
                }
            }
            HorizontalDivider(color = recordForegroundColor(record.category, record.colorIndex).copy(alpha = 0.2f))
            if (colorError) Text(appText(R.string.color_save_failed), style = MaterialTheme.typography.bodySmall)
        }
        FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PlaybackButton(record, playingId, playbackPosition, playbackLoading, onPlay, playbackEnabled, playbackPaused)
            if (!record.archived) IconButton(onClick = { onArchive(record) }, enabled = archiveEnabled) {
                Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_archive), appText(R.string.archive))
            }
        }
        if (playbackError) Text(appText(R.string.playback_failed), style = MaterialTheme.typography.bodySmall)
    }
}
