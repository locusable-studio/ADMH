package com.locusable.cuip

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.view.View
import android.view.WindowManager
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.*
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.locusable.cuip.data.settings.AssistantPreferences
import com.locusable.cuip.speech.*
import com.locusable.cuip.ui.assistant.ConversationAssistant
import com.locusable.cuip.ui.assistant.VoiceState
import com.locusable.cuip.ui.assistant.VoiceViewModel
import com.locusable.cuip.ui.theme.CuipTheme

class CuipVoiceSession(context: Context) : VoiceInteractionSession(context),
    SavedStateRegistryOwner, ViewModelStoreOwner, OnBackPressedDispatcherOwner {
    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry get() = savedState.savedStateRegistry
    override val viewModelStore = ViewModelStore()
    override val onBackPressedDispatcher = OnBackPressedDispatcher { requestClose() }
    private val voice by lazy {
        ViewModelProvider(this, ViewModelProvider.AndroidViewModelFactory(context.applicationContext as Application))[VoiceViewModel::class.java]
    }
    private var shown by mutableStateOf(false)
    private var closeRequested by mutableStateOf(false)
    private var generation by mutableIntStateOf(0)
    private var recordingRequest by mutableIntStateOf(0)
    private var content: ComposeView? = null

    override fun onCreate() {
        setTheme(R.style.Theme_Cuip_Assist)
        super.onCreate()
        savedState.performAttach()
        savedState.performRestore(null)
        registry.currentState = Lifecycle.State.CREATED
    }

    override fun onCreateContentView(): View {
        window.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setDimAmount(0f)
            attributes = attributes.apply { screenOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            setWindowAnimations(0)
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        return ComposeView(context).also { view ->
            content = view
            view.setViewTreeLifecycleOwner(this)
            view.setViewTreeSavedStateRegistryOwner(this)
            view.setViewTreeViewModelStoreOwner(this)
            view.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            view.setContent {
                CompositionLocalProvider(LocalOnBackPressedDispatcherOwner provides this) {
                    if (shown) key(generation) {
                        val presentation = generation
                        CuipTheme {
                            val autoRecord = AssistantPreferences.load(context).autoRecord
                            var autoListen by remember { mutableStateOf(autoRecord) }
                            ConversationAssistant(voice, onClose = { finishDismissal(presentation) },
                                onDismissing = { if (shown && generation == presentation) closeRequested = true },
                                dismissRequested = closeRequested,
                                autoStartRequest = recordingRequest.takeIf { autoRecord },
                                autoListen = autoListen,
                                onStartRecording = { autoListen = true; voice.start() },
                                onOpenNotes = { openApp(MainActivity.ACTION_OPEN_NOTES) },
                                onOpenNote = { id -> openApp(MainActivity.ACTION_OPEN_NOTES, id) },
                                onOpenSettings = {
                                    startAssistantActivity(Intent(context, MainActivity::class.java)
                                        .setAction(MainActivity.ACTION_OPEN_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                                    hide()
                                })
                        }
                    }
                }
            }
        }
    }

    private fun openApp(action: String, noteId: String? = null) {
        startAssistantActivity(Intent(context, MainActivity::class.java).setAction(action)
            .putExtra("recordId", noteId)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        hide()
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        android.util.Log.d("CuipAssistant", "show shown=$shown closing=$closeRequested generation=$generation")
        if (shown && !closeRequested) {
            val state = voice.state.value
            if (state !is VoiceState.Recording && state != VoiceState.Transcribing && state != VoiceState.Saving) {
                recordingRequest++
            }
            return
        }
        generation++
        closeRequested = false
        shown = true
        registry.currentState = Lifecycle.State.RESUMED
        content?.let { if (it.isAttachedToWindow) it.createComposition() }
    }

    private fun finishDismissal(presentation: Int) {
        if (shown && closeRequested && generation == presentation) hide()
    }

    private fun hideImmediately() {
        voice.closeAssistant()
        voice.stop()
        closeRequested = true
        hide()
    }

    private fun requestClose() {

        if (!shown) return
        voice.closeAssistant()
        voice.stop()
        closeRequested = true
    }

    override fun onBackPressed() = onBackPressedDispatcher.onBackPressed()
    override fun onCloseSystemDialogs() = hideImmediately()
    override fun onLockscreenShown() = hideImmediately()

    override fun onHide() {
        android.util.Log.d("CuipAssistant", "hide generation=$generation")
        closeRequested = false
        voice.closeAssistant()
        voice.stop()
        shown = false
        content?.disposeComposition()
        registry.currentState = Lifecycle.State.CREATED
        super.onHide()
    }

    override fun onDestroy() {
        android.util.Log.d("CuipAssistant", "destroy generation=$generation")
        closeRequested = false
        voice.closeAssistant()
        voice.stop()
        shown = false
        registry.currentState = Lifecycle.State.DESTROYED
        content?.disposeComposition()
        content = null
        viewModelStore.clear()
        super.onDestroy()
    }
}
