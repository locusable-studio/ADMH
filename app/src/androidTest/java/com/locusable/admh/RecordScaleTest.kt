package com.locusable.admh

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
import com.locusable.admh.data.CardRepository
import com.locusable.admh.ui.library.NoteLibraryScreen
import com.locusable.admh.ui.theme.AdmhTheme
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
                val database = com.locusable.admh.data.RecordingDatabase.get(context)
                val today = java.time.LocalDate.now().atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                database.saveAll((0 until 10000).associate { index ->
                    "${today + index}-abc" to JSONObject().put("text", "性能记录 $index")
                        .put("category", "note").put("aiState", "ready").put("durationMillis", 1)
                })
                val begin = SystemClock.elapsedRealtimeNanos()
                val records = CardRepository.list(context)
                val cold = (SystemClock.elapsedRealtimeNanos() - begin) / 1_000_000.0
                assertEquals(10000, records.size)
                CardRepository.update(context, records.first().id) { it.put("reminderText", "metadata update") }
                val update = SystemClock.elapsedRealtimeNanos()
                val changed = CardRepository.list(context)
                val warm = (SystemClock.elapsedRealtimeNanos() - update) / 1_000_000.0
                assertEquals("metadata update", changed.first().reminderText)
                assertSame(records.last(), changed.last())
                cold to warm
            }
            val libraryRecords = runBlocking { CardRepository.list(context) }
            compose.setContent {
                CompositionLocalProvider(LocalContext provides context) {
                    AdmhTheme { NoteLibraryScreen(libraryRecords, false, androidx.compose.foundation.layout.PaddingValues(16.dp), {}, {}) }
                }
            }
            compose.onNodeWithText("性能记录 9999").assertIsDisplayed()
            val list = compose.onNode(hasScrollToIndexAction())
            list.performScrollToIndex(libraryRecords.lastIndex)
            compose.waitForIdle()
            compose.onRoot().captureToImage().asAndroidBitmap().let { bitmap ->
                File(app.cacheDir, "scale-end.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
            Log.i("AdmhScale", "oldest bounds=" + compose.onNodeWithText("性能记录 0").fetchSemanticsNode().boundsInRoot)
            compose.onNodeWithTag("note-library").assertIsDisplayed()
            compose.onNodeWithText("性能记录 0").assertIsDisplayed()
            list.performTouchInput { swipeUp(durationMillis = 250) }
            compose.onNodeWithTag("note-library").assertIsDisplayed()
            repeat(8) { list.performTouchInput {
                swipe(androidx.compose.ui.geometry.Offset(width * 0.85f, height * 0.8f),
                    androidx.compose.ui.geometry.Offset(width * 0.85f, height * 0.2f), durationMillis = 250)
            } }
            compose.onNodeWithTag("note-library").assertIsDisplayed()
            Log.i("AdmhScale", "records=10000 coldMs=${coldAndWarm.first} changedRecordRefreshMs=${coldAndWarm.second}")
        } finally {
            com.locusable.admh.data.RecordingDatabase.get(context).close()
            root.deleteRecursively()
        }
    }
}
