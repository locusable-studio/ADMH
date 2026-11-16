package com.locusable.admh.speech

import android.Manifest
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MicrophoneCaptureTest {
    @get:Rule val compose = createComposeRule()

    @Test fun cancellingCaptureReleasesMicrophoneForNextRecording() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
        compose.setContent { }
        val first = RecordingDraft.begin(context)
        val second = RecordingDraft.begin(context)
        try {
            val started = CompletableDeferred<Unit>()
            var level = -1f
            val capture = launch(Dispatchers.IO) {
                MicrophoneCapture.capture(context, first, false, AtomicBoolean(false),
                    onLevel = { level = it }, onElapsed = { started.complete(Unit) })
            }
            withTimeout(5000) { started.await() }
            capture.cancelAndJoin()
            assertEquals(0f, level, 0f)
            val result = withContext(Dispatchers.IO) {
                MicrophoneCapture.capture(context, second, false, AtomicBoolean(true), {}, {})
            }
            assertTrue(result.isEmpty())
        } finally {
            withContext(Dispatchers.IO) { first.discard(); second.discard() }
            RecordingDraft.release(first.id)
            RecordingDraft.release(second.id)
        }
    }
}
