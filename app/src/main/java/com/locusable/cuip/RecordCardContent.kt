package com.locusable.cuip

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.locusable.cuip.speech.RecordingStore
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.locusable.cuip.speech.SavedRecording

@Composable
internal fun recordContainerColor(category: String, colorIndex: Int = 0) = customRecordColor(colorIndex) ?: when (category) {
    "todo" -> MaterialTheme.colorScheme.secondaryContainer
    "item" -> MaterialTheme.colorScheme.tertiaryContainer
    else -> MaterialTheme.colorScheme.surfaceContainerHigh
}

@Composable
internal fun recordForegroundColor(category: String, colorIndex: Int = 0) = customRecordForeground(colorIndex) ?: when (category) {
    "todo" -> MaterialTheme.colorScheme.onSecondaryContainer
    "item" -> MaterialTheme.colorScheme.onTertiaryContainer
    else -> MaterialTheme.colorScheme.onSurface
}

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
    playbackPaused: Boolean = false
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var savingColor by remember(record.id) { mutableStateOf(false) }
    var colorError by remember(record.id) { mutableStateOf(false) }
    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showColors && !record.archived) {
            RecordColorPicker(record.category, record.colorIndex, !savingColor) { color ->
                if (color != record.colorIndex) {
                    savingColor = true
                    colorError = false
                    scope.launch {
                        try { colorError = !RecordingStore.setColor(context, record.id, color) }
                        catch (error: CancellationException) { throw error }
                        catch (_: Exception) { colorError = true }
                        finally { savingColor = false }
                    }
                }
            }
            HorizontalDivider(color = recordForegroundColor(record.category, record.colorIndex).copy(alpha = 0.2f))
            if (colorError) Text("颜色未保存，请重试", style = MaterialTheme.typography.bodySmall)
        }
        RecordContent(record)
        FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PlaybackButton(record, playingId, playbackPosition, playbackLoading, onPlay, playbackEnabled, playbackPaused)
            if (!record.archived) IconButton(enabled = archiveEnabled, onClick = { onArchive(record) },
                colors = IconButtonDefaults.iconButtonColors(contentColor = LocalContentColor.current)) {
                AppIcon(R.drawable.ic_archive, "归档记录")
            }
        }
        if (playbackError) Text("播放失败，请重试", style = MaterialTheme.typography.bodySmall)
    }
}
