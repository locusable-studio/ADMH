package com.locusable.admh.ui.memory

import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.memory.AudioTags

internal fun AudioTags.label(): String = listOfNotNull(
    when (emotion) {
        "happy" -> R.string.audio_emotion_happy
        "sad" -> R.string.audio_emotion_sad
        "angry" -> R.string.audio_emotion_angry
        "neutral" -> R.string.audio_emotion_neutral
        "fearful" -> R.string.audio_emotion_fearful
        "disgusted" -> R.string.audio_emotion_disgusted
        "surprised" -> R.string.audio_emotion_surprised
        else -> null
    }?.let { appText(R.string.audio_emotion_tag, appText(it)) },
    when (event) {
        "speech" -> R.string.audio_event_speech
        "bgm" -> R.string.audio_event_music
        "applause" -> R.string.audio_event_applause
        "laughter" -> R.string.audio_event_laughter
        "cry" -> R.string.audio_event_cry
        "sneeze" -> R.string.audio_event_sneeze
        "breath" -> R.string.audio_event_breath
        "cough" -> R.string.audio_event_cough
        else -> null
    }?.let { appText(R.string.audio_event_tag, appText(it)) },
).joinToString(" · ")
