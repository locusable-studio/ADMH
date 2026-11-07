package com.locusable.cuip
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.speech.RecordingStore
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
class ArchiveTest {
    @Test fun cardArchivePreservesAllItemsAndAudio() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = RecordingStore.save(context, floatArrayOf(0.1f), "钥匙和护照在抽屉")!!
        try {
            RecordingStore.update(context, id) { json ->
                json.put("category", "item").put("aiState", "ready").put("items", JSONArray().apply {
                    for (name in listOf("钥匙", "护照")) put(JSONObject().put("name", name).put("location", "抽屉"))
                })
            }
            assertFalse(RecordingStore.get(context,id)!!.archived)
            RecordingStore.archive(context, id)
            val archived=RecordingStore.get(context,id)!!
            assertTrue(archived.archived)
            assertEquals(2, archived.items.size)
            assertTrue(archived.items.all { it.archived })
            assertTrue(archived.audio.isFile)
            assertEquals("钥匙和护照在抽屉",archived.text)
        } finally { RecordingStore.delete(context,id) }
    }
}
