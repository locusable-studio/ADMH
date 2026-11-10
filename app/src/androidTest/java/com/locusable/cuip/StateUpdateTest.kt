package com.locusable.cuip

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.agent.IntakeAgent
import com.locusable.cuip.agent.IntakeVerdict
import com.locusable.cuip.ai.*
import com.locusable.cuip.application.conversation.ConversationCoordinator
import com.locusable.cuip.application.intake.IntakeCommitter
import com.locusable.cuip.data.CardRepository
import com.locusable.cuip.domain.card.MeasurementEntry
import com.locusable.cuip.domain.memory.CardMemory
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StateUpdateTest {
    @Test fun explicitLocationAndMeasurementUpdatesUseRecalledCard() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        for (category in listOf("item", "measurement")) {
            val folder = java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(), "state-update-").toFile()
            val context = object : ContextWrapper(base) { override fun getFilesDir() = folder }
            try {
                val original = if (category == "item") "车停在负一层" else "手机电量50%"
                val source = if (category == "item") "把车的位置改为负三层" else "把手机电量改为75%"
                val targetId = CardRepository.save(context, floatArrayOf(0f), original)!!
                CardRepository.update(context, targetId) {
                    it.put("aiState", "ready").put("category", category)
                    if (category == "item") it.put("items", JSONArray().put(JSONObject()
                        .put("name", "车").put("location", "负一层").put("symbol", "directions_car")))
                    else it.put("measurementEntry", MeasurementEntry("手机电量", "50", "%").toJson())
                }
                val target = CardRepository.get(context, targetId)!!
                val commandId = CardRepository.save(context, floatArrayOf(0f), source)!!
                CardRepository.update(context, commandId) { it.put("aiState", "pending") }
                val candidate = JSONObject().put("category", category)
                val patch = JSONObject()
                if (category == "item") {
                    val locations = JSONArray().put(JSONObject().put("name", "车").put("location", "负三层"))
                    candidate.put("items", locations)
                    patch.put("itemLocations", locations)
                } else {
                    val value = MeasurementEntry("手机电量", "75", "%").toJson()
                    candidate.put("measurementEntry", value)
                    patch.put("measurementEntry", value)
                }
                val memory = CardMemory(target.id, target.revision, target.text, category, target.createdAt,
                    target.items.map { it.name }, measurement = target.measurementEntry)
                var searches = 0
                var calls = 0
                val drafts = IntakeAgent(
                    next = { history ->
                        calls++
                        val entry = JSONObject().put("text", source).put("intent", JSONObject().put("mode", "update").put("category", "auto").put("quote", source))
                        if (calls == 1) return@IntakeAgent JSONObject().put("tool", "search").put("query", target.text).toString()
                        else {
                            assertTrue(history.toString().contains(targetId))
                            entry.put("operation", "update").put("memoryId", targetId)
                                .put("reference", if (category == "item") "车" else "手机").put("patch", patch)
                        }
                        JSONObject().put("tool", "submit").put("entries", JSONArray().put(entry)).toString()
                    },
                    search = { searches++; listOf(memory) },
                    review = { _, values, recalled ->
                        assertEquals("update", values.single().getString("operation"))
                        assertEquals(targetId, recalled.single().id)
                        IntakeVerdict("complete", "none")
                    }
                ).run(source)
                assertEquals(1, searches)
                assertEquals(2, calls)
                ConversationCoordinator.operationNotice.value = null
                assertTrue(IntakeCommitter.commitIntake(context, CardRepository.get(context, commandId)!!, drafts))
                val cards = CardRepository.list(context).filter { !it.archived }
                assertEquals(listOf(targetId), cards.map { it.id })
                if (category == "item") {
                    assertEquals("负三层", cards.single().items.single().location)
                } else {
                    assertEquals("75", cards.single().measurementEntry!!.value)
                    assertTrue(ConversationCoordinator.operationNotice.value!!.message.contains("50 %"))
                    assertTrue(ConversationCoordinator.operationNotice.value!!.message.contains("75 %"))
                }
            } finally { folder.deleteRecursively() }
        }
    }
}
