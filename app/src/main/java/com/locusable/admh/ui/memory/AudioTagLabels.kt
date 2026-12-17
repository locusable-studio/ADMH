package com.locusable.admh.ui.memory

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.memory.AudioTags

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
    if (emotion != null) AudioLabel(emotion, appText(R.string.audio_emotion_tag, emotion))
    if (event != null) AudioLabel(event, appText(R.string.audio_event_tag, event))
}

@Composable
private fun AudioLabel(label: String, description: String) {
    Text("#$label", Modifier.clearAndSetSemantics { contentDescription = description },
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
