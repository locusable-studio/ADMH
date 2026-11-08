package com.locusable.cuip

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.core.content.ContextCompat
import androidx.lifecycle.*
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.locusable.cuip.speech.*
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
    private var permissionDenied = false
    private var resumeRecording = false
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
                        CuipTheme {
                            val model by voice.models.state.collectAsState()
                            var ready by remember { mutableStateOf(false) }
                            var started by remember(recordingRequest) { mutableStateOf(permissionDenied || (!AssistantPreferences.load(context).autoRecord && !resumeRecording)) }
                            LaunchedEffect(ready, model, closeRequested, recordingRequest) {
                                if (ready && model == ModelState.Ready && !started && !closeRequested) {
                                    started = true
                                    startRecording()
                                }
                            }
                            CapsuleAssistant(voice, onClose = { hide() },
                                onSettings = {
                                    startAssistantActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        android.net.Uri.parse("package:${context.packageName}")))
                                    hide()
                                }, onShown = { ready = true }, onDismissing = { ready = false },
                                dismissRequested = closeRequested, onStartRecording = ::startRecording)
                        }
                    }
                }
            }
        }
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        if (shown) {
            val state = voice.state.value
            if (!closeRequested && state !is VoiceState.Recording && state != VoiceState.Transcribing && state != VoiceState.Saving) {
                permissionDenied = false
                recordingRequest++
            }
            return
        }
        resumeRecording = args?.getBoolean("resumeRecording", false) == true
        permissionDenied = args?.getBoolean("permissionDenied", false) == true
        if (permissionDenied) voice.permissionDenied()
        generation++
        closeRequested = false
        shown = true
        registry.currentState = Lifecycle.State.RESUMED
        content?.let { if (it.isAttachedToWindow) it.createComposition() }
    }

    private fun startRecording() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            voice.start()
        } else {
            startAssistantActivity(Intent(context, AssistActivity::class.java))
            hide()
        }
    }

    private fun requestClose() {

        if (!shown) return
        voice.cancelRecording()
        closeRequested = true
    }

    override fun onBackPressed() = onBackPressedDispatcher.onBackPressed()
    override fun onCloseSystemDialogs() = requestClose()
    override fun onLockscreenShown() { hide() }

    override fun onHide() {
        voice.cancelRecording()
        shown = false
        content?.disposeComposition()
        registry.currentState = Lifecycle.State.CREATED
        super.onHide()
    }

    override fun onDestroy() {
        voice.cancelRecording()
        shown = false
        registry.currentState = Lifecycle.State.DESTROYED
        content?.disposeComposition()
        content = null
        viewModelStore.clear()
        super.onDestroy()
    }
}
