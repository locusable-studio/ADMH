package com.locusable.admh.ui.memory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.memory.AudioTags

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AudioTagLabels(tags: AudioTags) {
    val emotion = when (tags.emotion) {
        "happy" -> R.string.audio_emotion_happy
        "sad" -> R.string.audio_emotion_sad
        "angry" -> R.string.audio_emotion_angry
        "neutral" -> R.string.audio_emotion_neutral
        "fearful" -> R.string.audio_emotion_fearful
        "disgusted" -> R.string.audio_emotion_disgusted
        "surprised" -> R.string.audio_emotion_surprised
        else -> null
    }?.let { appText(it) }
    val event = when (tags.event) {
        "speech" -> R.string.audio_event_speech
        "bgm" -> R.string.audio_event_music
        "applause" -> R.string.audio_event_applause
        "laughter" -> R.string.audio_event_laughter
        "cry" -> R.string.audio_event_cry
        "sneeze" -> R.string.audio_event_sneeze
        "breath" -> R.string.audio_event_breath
        "cough" -> R.string.audio_event_cough
        else -> null
    }?.let { appText(it) }
    if (emotion == null && event == null) return

    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        emotion?.let {
            AudioTag(it, appText(R.string.audio_emotion_tag, it),
                MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
        }
        event?.let {
            AudioTag(it, appText(R.string.audio_event_tag, it),
                MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
        }
    }
}

@Composable
private fun AudioTag(label: String, description: String, background: Color, foreground: Color) {
    Surface(
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        shape = RoundedCornerShape(50),
        color = background,
        contentColor = foreground,
    ) {
        Text(label, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall)
    }
}
