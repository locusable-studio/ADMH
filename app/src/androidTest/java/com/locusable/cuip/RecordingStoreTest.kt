package com.locusable.cuip

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.speech.RecordingStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(AndroidJUnit4::class)
class RecordingStoreTest {
    @Test fun deletionRemovesOnlyTheSelectedRecordAndItsAudio() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val first = RecordingStore.save(context, floatArrayOf(0.1f), "删除测试")!!
        val second = RecordingStore.save(context, floatArrayOf(0.2f), "保留测试")!!
        try {
            RecordingStore.delete(context, first)
            assertFalse(File(context.filesDir, "recordings/$first.wav").exists())
            assertFalse(File(context.filesDir, "recordings/$first.json").exists())
            assertFalse(RecordingStore.list(context).any { it.id == first })
            assertTrue(RecordingStore.list(context).any { it.id == second })
        } finally {
            RecordingStore.delete(context, first)
            RecordingStore.delete(context, second)
        }
    }

    @Test fun blankTranscriptDoesNotCreateAnyFiles() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "recordings")
        val before = directory.list().orEmpty().toSet()
        assertNull(RecordingStore.save(context, floatArrayOf(0.1f), "  \n  "))
        assertEquals(before, directory.list().orEmpty().toSet())
    }

    @Test fun audioAndCorrectedTextSurviveReload() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = RecordingStore.save(context, floatArrayOf(-1f, 0f, 1f), "识别后的中文文本")!!
        try {
            val audioOnly = RecordingStore.list(context).first { it.id == id }
            val bytes = audioOnly.audio.readBytes()
            assertEquals(50, bytes.size)
            assertEquals("RIFF", String(bytes, 0, 4))
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(16000, buffer.getInt(24))
            assertEquals(-32768, buffer.getShort(44).toInt())
            assertEquals(32767, buffer.getShort(48).toInt())
            assertEquals("识别后的中文文本", RecordingStore.list(context).first { it.id == id }.text)
            assertEquals(1, RecordingStore.list(context).count { it.id == id })
            assertTrue(File(context.filesDir, "recordings/$id.json").exists())
        } finally {
            File(context.filesDir, "recordings/$id.wav").delete()
            File(context.filesDir, "recordings/$id.txt").delete()
            File(context.filesDir, "recordings/$id.json").delete()
        }
    }
}
