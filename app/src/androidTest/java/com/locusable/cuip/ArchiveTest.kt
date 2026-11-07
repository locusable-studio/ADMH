package com.locusable.cuip
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.speech.RecordingStore
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
class ArchiveTest {
    @Test fun partialItemArchivePreservesOtherItemsAndAudio() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = RecordingStore.save(context, floatArrayOf(0.1f), "钥匙和护照在抽屉")!!
        try {
            RecordingStore.update(context, id) { json ->
                json.put("category", "item").put("aiState", "ready").put("items", JSONArray().apply {
                    for (name in listOf("钥匙", "护照")) put(JSONObject().put("name", name).put("location", "抽屉"))
                })
            }
            assertFalse(RecordingStore.get(context,id)!!.archived)
            RecordingStore.archive(context,id,"钥匙","抽屉")
            val partial=RecordingStore.get(context,id)!!
            assertFalse(partial.archived)
            assertTrue(partial.items[0].archived)
            assertFalse(partial.items[1].archived)
            RecordingStore.archive(context,id,"护照","抽屉")
            val archived=RecordingStore.get(context,id)!!
            assertTrue(archived.archived)
            assertTrue(archived.audio.isFile)
            assertEquals("钥匙和护照在抽屉",archived.text)
        } finally { RecordingStore.delete(context,id) }
    }
}
