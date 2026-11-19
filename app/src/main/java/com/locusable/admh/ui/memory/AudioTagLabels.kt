package com.locusable.admh.ui.memory

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.memory.AudioTags

@Composable
internal fun AudioTaggedTranscript(text: AnnotatedString, tags: AudioTags?, metadataAbove: Boolean = false) {
    val emotion = when (tags?.emotion) {
        "happy" -> R.string.audio_emotion_happy
        "sad" -> R.string.audio_emotion_sad
        "angry" -> R.string.audio_emotion_angry
        "neutral" -> R.string.audio_emotion_neutral
        "fearful" -> R.string.audio_emotion_fearful
        "disgusted" -> R.string.audio_emotion_disgusted
        "surprised" -> R.string.audio_emotion_surprised
        else -> null
    }?.let { appText(it) }
    val event = when (tags?.event) {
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
    if (emotion == null && event == null) {
        Text(text, style = MaterialTheme.typography.bodyMedium)
        return
    }

    val inlineContent = buildMap {
        emotion?.let { put("emotion", audioTag(it, appText(R.string.audio_emotion_tag, it))) }
        event?.let { put("event", audioTag(it, appText(R.string.audio_event_tag, it))) }
    }
    val metadata = buildAnnotatedString {
        emotion?.let {
            appendInlineContent("emotion", it)
            append(' ')
        }
        event?.let {
            appendInlineContent("event", it)
            append(' ')
        }
    }
    if (metadataAbove) {
        Text(metadata, inlineContent = inlineContent, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    } else Text(metadata + text, inlineContent = inlineContent, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun audioTag(label: String, description: String): InlineTextContent {
    val text = "#$label"
    val style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 16.sp)
    val size = rememberTextMeasurer().measure(text, style = style).size
    val placeholder = with(LocalDensity.current) {
        Placeholder(
            width = size.width.toSp(),
            height = size.height.toSp(),
            placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
        )
    }
    return InlineTextContent(placeholder) {
        Box(
            modifier = Modifier.fillMaxSize().clearAndSetSemantics { contentDescription = description },
            contentAlignment = Alignment.Center,
        ) {
            Text(text, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, softWrap = false)
        }
    }
}
