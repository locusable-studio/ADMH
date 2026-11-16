package com.locusable.cuip

import android.app.Application
import android.content.ContextWrapper
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.locusable.cuip.data.CardRepository
import com.locusable.cuip.ui.library.NoteLibraryScreen
import com.locusable.cuip.ui.theme.CuipTheme
import java.io.File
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
            val libraryRecords = runBlocking { CardRepository.list(context) }
            compose.setContent {
                CompositionLocalProvider(LocalContext provides context) {
                    CuipTheme { NoteLibraryScreen(libraryRecords, false, null, androidx.compose.foundation.layout.PaddingValues(16.dp), {}, {}) }
                }
            }
            compose.onNodeWithText("性能记录 9999").assertIsDisplayed()
            val list = compose.onNode(hasScrollToIndexAction())
            list.performScrollToIndex(10002)
            compose.waitForIdle()
            compose.onRoot().captureToImage().asAndroidBitmap().let { bitmap ->
                File(app.cacheDir, "scale-end.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
            Log.i("CuipScale", "oldest bounds=" + compose.onNodeWithText("性能记录 0").fetchSemanticsNode().boundsInRoot)
            compose.onNodeWithTag("note-library").assertIsDisplayed()
            compose.onNodeWithText("性能记录 0").assertIsDisplayed()
            list.performTouchInput { swipeUp(durationMillis = 250) }
            compose.onNodeWithTag("note-library").assertIsDisplayed()
            repeat(8) { list.performTouchInput {
                swipe(androidx.compose.ui.geometry.Offset(width * 0.85f, height * 0.8f),
                    androidx.compose.ui.geometry.Offset(width * 0.85f, height * 0.2f), durationMillis = 250)
            } }
            compose.onNodeWithTag("note-library").assertIsDisplayed()
            Log.i("CuipScale", "records=10000 coldMs=${coldAndWarm.first} changedRecordRefreshMs=${coldAndWarm.second}")
        } finally {
            root.deleteRecursively()
        }
    }
}
