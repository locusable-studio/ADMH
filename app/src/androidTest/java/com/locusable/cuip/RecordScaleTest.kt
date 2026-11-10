package com.locusable.cuip

import android.app.Application
import android.content.ContextWrapper
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.locusable.cuip.data.CardRepository
import com.locusable.cuip.speech.*
import com.locusable.cuip.ui.assistant.CapsuleAssistant
import com.locusable.cuip.ui.assistant.VoiceViewModel
import com.locusable.cuip.ui.theme.CuipTheme
import java.io.File
import java.util.Collections
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class RecordScaleTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun tenThousandRecordsLoadUpdateAndScroll() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val root = File(app.cacheDir, "scale-${System.nanoTime()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
        val frames = Collections.synchronizedList(mutableListOf<Double>())
        val thread = HandlerThread("scale-frames").apply { start() }
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ -> frames.add(metrics.getMetric(FrameMetrics.TOTAL_DURATION) / 1_000_000.0) }
        var listening = false
        try {
            val coldAndWarm = runBlocking(Dispatchers.IO) {
                val folder = File(root, "recordings").apply { mkdirs() }
                repeat(10000) { index ->
                    val id = "${1700000000000L + index}-abc"
                    File(folder, "$id.wav").writeBytes(ByteArray(76))
                    File(folder, "$id.json").writeText(JSONObject().put("text", "性能记录 $index").put("category", "note").toString())
                }
                val begin = SystemClock.elapsedRealtimeNanos()
                val records = CardRepository.list(context)
                val cold = (SystemClock.elapsedRealtimeNanos() - begin) / 1_000_000.0
                assertEquals(10000, records.size)
                CardRepository.setColor(context, records.first().id, 12)
                val update = SystemClock.elapsedRealtimeNanos()
                val changed = CardRepository.list(context)
                val warm = (SystemClock.elapsedRealtimeNanos() - update) / 1_000_000.0
                assertEquals(12, changed.first().colorIndex)
                assertSame(records.last(), changed.last())
                cold to warm
            }
            compose.activity.window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper))
            listening = true
            var dismissed = false
            val voice = VoiceViewModel(app, context)
            compose.setContent {
                CompositionLocalProvider(LocalContext provides context) {
                    CuipTheme { CapsuleAssistant(voice, { dismissed = true }) }
                }
            }
            compose.onNodeWithText("性能记录 9999").assertIsDisplayed()
            val list = compose.onNode(hasScrollToIndexAction())
            frames.clear()
            assertFalse(dismissed)
            list.performScrollToIndex(9999)
            compose.waitForIdle()
            compose.onRoot().captureToImage().asAndroidBitmap().let { bitmap ->
                File(app.cacheDir, "scale-end.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
            Log.i("CuipScale", "oldest bounds=" + compose.onNodeWithText("性能记录 0").fetchSemanticsNode().boundsInRoot)
            assertFalse("Capsule dismissed during scroll", dismissed)
            compose.onNodeWithText("性能记录 0").assertIsDisplayed()
            list.performTouchInput { swipeUp(durationMillis = 250) }
            assertFalse("Blank-area drag must not dismiss", dismissed)
            repeat(8) { list.performTouchInput {
                swipe(androidx.compose.ui.geometry.Offset(width * 0.85f, height * 0.8f),
                    androidx.compose.ui.geometry.Offset(width * 0.85f, height * 0.2f), durationMillis = 250)
            } }
            assertFalse("Capsule dismissed during swipe", dismissed)
            val measured = synchronized(frames) { frames.sorted() }
            assertTrue(measured.isNotEmpty())
            Log.i("CuipScale", "records=10000 coldMs=${coldAndWarm.first} changedRecordRefreshMs=${coldAndWarm.second} frames=${measured.size} medianFrameMs=${measured[measured.size / 2]} p95FrameMs=${measured[(measured.size * .95).toInt().coerceAtMost(measured.lastIndex)]}")
        } finally {
            if (listening) compose.activity.window.removeOnFrameMetricsAvailableListener(listener)
            thread.quitSafely()
            root.deleteRecursively()
        }
    }
}
