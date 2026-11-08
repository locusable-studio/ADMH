package com.locusable.cuip

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.speech.RecordingStore
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

@RunWith(AndroidJUnit4::class)
class RecordExportTest {
    @Test fun exportIncludesActiveArchivedTextMetadataAndOriginalAudio() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val active = RecordingStore.save(context, floatArrayOf(0.1f), "未归档中文\n第二行")!!
        val archived = RecordingStore.save(context, floatArrayOf(-0.2f), "已归档记录")!!
        try {
            RecordingStore.archive(context, archived)
            val output = ByteArrayOutputStream()
            val progress = mutableListOf<Pair<Int, Int>>()
            val count = RecordingStore.exportAll(context, output) { done, total -> progress.add(done to total) }
            assertEquals(0, progress.first().first)
            assertEquals(progress.last().second, progress.last().first)
            assertTrue(progress.zipWithNext().all { (a, b) -> b.first >= a.first && b.second == a.second })
            val entries = mutableMapOf<String, ByteArray>()
            ZipInputStream(output.toByteArray().inputStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entries[entry.name] = zip.readBytes()
                }
            }
            assertEquals(count * 3, entries.size)
            assertEquals("未归档中文\n第二行", entries.getValue("$active.txt").toString(Charsets.UTF_8))
            assertEquals("已归档记录", entries.getValue("${archived}_achived.txt").toString(Charsets.UTF_8))
            assertFalse(entries.containsKey("$archived.txt"))
            assertFalse(entries.containsKey("${active}_achived.txt"))
            assertTrue(JSONObject(entries.getValue("$archived.json").toString(Charsets.UTF_8)).getBoolean("archived"))
            for (id in listOf(active, archived)) {
                assertArrayEquals(RecordingStore.get(context, id)!!.audio.readBytes(), entries.getValue("$id.wav"))
                assertEquals("$id.wav", JSONObject(entries.getValue("$id.json").toString(Charsets.UTF_8)).getString("audio"))
            }
        } finally {
            RecordingStore.delete(context, active)
            RecordingStore.delete(context, archived)
        }
    }

    @Test fun slowExportDoesNotBlockUpdatesAndKeepsOpenedAudioAfterDeletion() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = java.io.File(context.cacheDir, "export-concurrent-${System.nanoTime()}").apply { mkdirs() }
        val isolated = object : android.content.ContextWrapper(context) { override fun getFilesDir() = root }
        val id = RecordingStore.save(isolated, FloatArray(160) { 0.2f }, "并发导出")!!
        val expected = RecordingStore.get(isolated, id)!!.audio.readBytes()
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val bytes = ByteArrayOutputStream()
        val output = object : java.io.OutputStream() {
            override fun write(value: Int) {
                entered.countDown()
                check(release.await(10, java.util.concurrent.TimeUnit.SECONDS))
                bytes.write(value)
            }
        }
        val job = async(Dispatchers.IO) { RecordingStore.exportAll(isolated, output) }
        try {
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            withTimeout(2000) {
                RecordingStore.archive(isolated, id)
                RecordingStore.delete(isolated, id)
            }
            release.countDown()
            job.await()
            val entries = mutableMapOf<String, ByteArray>()
            ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
                while (true) { val entry = zip.nextEntry ?: break; entries[entry.name] = zip.readBytes() }
            }
            assertArrayEquals(expected, entries.getValue("$id.wav"))
            assertEquals("并发导出", entries.getValue("$id.txt").toString(Charsets.UTF_8))
        } finally {
            release.countDown()
            job.cancelAndJoin()
            RecordingStore.delete(isolated, id)
            root.deleteRecursively()
        }
    }
}
