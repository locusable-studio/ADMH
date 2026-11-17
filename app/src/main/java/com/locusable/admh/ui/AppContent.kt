package com.locusable.admh.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.appText
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.speech.*
import com.locusable.admh.ui.settings.SettingsScaffold
import com.locusable.admh.ui.settings.rememberMicrophoneAllowed
import com.locusable.admh.ui.settings.rememberSettingsAttention
import com.locusable.admh.ui.settings.settingLabel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AppContent(
    assistantEnabled: Boolean,
    recordings: List<CardRecord>,
    onArchive: (CardRecord) -> Unit,
    onSetAssistant: () -> Unit,
    notificationsAllowed: Boolean = true,
    exactAllowed: Boolean = true,
    onNotifications: () -> Unit = {},
    onExactAlarm: () -> Unit = {},
    initialSettings: Boolean = false,
    onSetColor: (suspend (String, Int) -> Boolean)? = null,
    home: (@Composable (PaddingValues, () -> Unit, () -> Unit, (String) -> Unit) -> Unit)? = null,
) {
    var libraryRequested by rememberSaveable { mutableStateOf(false) }
    var settings by rememberSaveable { mutableStateOf(initialSettings) }

    var profile by rememberSaveable { mutableStateOf<AiProfile?>(null) }
    var speakerEdit by rememberSaveable { mutableStateOf<String?>(null) }
    var settingsPage by rememberSaveable { mutableStateOf<String?>(null) }
    var microphoneAllowed by rememberMicrophoneAllowed()
    val permissionsNeedAction = !microphoneAllowed
    val settingsAttention = rememberSettingsAttention(microphoneAllowed,
        recordings.any { !it.archived && it.aiState == "awaiting_model" })
    val focusManager = LocalFocusManager.current
    val settingsScroll = rememberScrollState()
val detailOpen = settings || libraryRequested
val navigateBack: () -> Unit = {
    focusManager.clearFocus()
    when {
        profile != null -> profile = null
        settingsPage == "声纹" && speakerEdit != null -> speakerEdit = null
        !settings && libraryRequested -> {
            libraryRequested = false
        }
        settingsPage == "语音模型" -> settingsPage = "模型设置"
        settingsPage == "声纹模型" -> settingsPage = "模型设置"
        settingsPage == "向量模型" -> settingsPage = "模型设置"
        settingsPage == "自定义词汇" -> settingsPage = "功能设置"
        settingsPage != null -> settingsPage = null
        else -> settings = false
    }
}
val backProgress = remember { androidx.compose.animation.core.Animatable(0f) }
var backFromLeft by remember { mutableStateOf(true) }
val backScope = rememberCoroutineScope()
androidx.activity.compose.PredictiveBackHandler(enabled = detailOpen) { events ->
    try {
        events.collect { event ->
            backFromLeft = event.swipeEdge == androidx.activity.BackEventCompat.EDGE_LEFT
            backProgress.snapTo(event.progress)
        }
        navigateBack()
        backProgress.snapTo(0f)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        backScope.launch { backProgress.animateTo(0f) }
        throw cancelled
    }
}
MaterialTheme {
    Box(Modifier.fillMaxSize()) {
        if (home != null) {
            Box(Modifier.fillMaxSize().then(if (detailOpen) Modifier.clearAndSetSemantics { } else Modifier)) {
                SettingsScaffold { homePadding ->
                    home(homePadding, { focusManager.clearFocus(); settings = true; settingsPage = null },
                        { focusManager.clearFocus(); libraryRequested = true },
                        { page -> focusManager.clearFocus(); settings = true; settingsPage = page })
                }
            }
        }
    if (detailOpen || home == null) SettingsScaffold(bottomBar = if (detailOpen) ({
        val title = when {
            settingsPage == "声纹" && speakerEdit != null -> appText(R.string.speakers)
            profile != null -> settingLabel("模型设置")
            settings && settingsPage == "语音模型" -> settingLabel("模型设置")
            settings && settingsPage == "声纹模型" -> settingLabel("模型设置")
            settings && settingsPage == "向量模型" -> settingLabel("模型设置")
            settings && settingsPage == "自定义词汇" -> settingLabel("功能设置")
            settings && settingsPage != null -> appText(R.string.settings)
            settings && libraryRequested -> appText(R.string.note_library)
            else -> appText(R.string.home)
        }
        com.locusable.admh.ui.settings.SettingsBottomBack(title, navigateBack)
    }) else null) { padding ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
key(settings, profile, settingsPage) {
val displaySettings = settings
val displayProfile = profile
val displayPage = settingsPage
Box(Modifier.fillMaxSize().graphicsLayer {
    val progress = backProgress.value
    scaleX = 1f - 0.08f * progress
    scaleY = scaleX
    translationX = (if (backFromLeft) 1 else -1) * 16.dp.toPx() * progress
    shape = RoundedCornerShape(32.dp * progress)
    clip = progress > 0f
}, contentAlignment = Alignment.TopCenter) {
when {
displayProfile != null || displayPage != null || displaySettings ->
    com.locusable.admh.ui.settings.SettingsContent(
        displayProfile, displayPage, displaySettings, padding,
        microphoneAllowed, { microphoneAllowed = it }, notificationsAllowed, exactAllowed,
        onNotifications, onExactAlarm, speakerEdit, { speakerEdit = it },
        settingsAttention, settingsScroll, { settingsPage = it }, { profile = it })
                else -> com.locusable.admh.ui.library.NoteLibraryScreen(recordings, false,
                    padding, onArchive, navigateBack, onSetColor,
                    showBack = home != null)
            }
            }
}

        }
    }
}

}

}
