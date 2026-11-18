package com.locusable.admh

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.ai.*
import com.locusable.admh.application.conversation.ConversationCoordinator
import com.locusable.admh.application.intake.IntakeCommitter
import com.locusable.admh.application.intake.IntakeReview
import com.locusable.admh.data.CardRepository
import com.locusable.admh.domain.card.CardPatchApplier
import com.locusable.admh.domain.memory.CardMemory
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ItemUpdateTest {
    @Test fun locationUpdatePersistsAndReportsActualChange() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(), "item-update-").toFile()
        val context = object : ContextWrapper(base) { override fun getFilesDir() = folder }
        try {
            val targetId = CardRepository.save(context, floatArrayOf(0f), "车在负二层")!!
            CardRepository.update(context, targetId) {
                it.put("aiState", "ready").put("category", "item").put("items", JSONArray()
                    .put(JSONObject().put("name", "车").put("location", "负二层").put("symbol", "directions_car"))
                    .put(JSONObject().put("name", "钥匙").put("location", "玄关").put("symbol", "key")))
            }
            val target = CardRepository.get(context, targetId)!!
            val source = "车位置改为负三层"
            val commandId = CardRepository.save(context, floatArrayOf(0f), source)!!
            CardRepository.update(context, commandId) { it.put("aiState", "pending") }
            val pending = CardRepository.get(context, commandId)!!
            val memory = CardMemory(target.id, target.revision, target.text, target.category, target.createdAt,
                target.items.map { it.name })
            fun draft(patch: JSONObject) = JSONObject().put("text", source).put("sourceStart", 0)
                .put("sourceEnd", source.length).put("category", "note").put("operation", "update")
                .put("patch", patch).put("memoryReference", JSONObject().put("id", targetId)
                    .put("revision", target.revision).put("quote", "车"))
            val textOnly = draft(JSONObject().put("text", "车在负三层"))
            assertTrue(runCatching { IntakeReview.validate(source, listOf(textOnly), mapOf(targetId to memory)) }.isFailure)
            val patch = JSONObject().put("itemLocations", JSONArray()
                .put(JSONObject().put("name", "车").put("location", "负三层")))
            val update = draft(patch)
            IntakeReview.validate(source, listOf(update), mapOf(targetId to memory))
            ConversationCoordinator.operationNotice.value = null
            assertTrue(IntakeCommitter.commitIntake(context, pending, listOf(update)))
            val saved = CardRepository.get(context, targetId)!!
            assertEquals("负三层", saved.items[0].location)
            assertEquals("directions_car", saved.items[0].symbol)
            assertEquals(target.items[1], saved.items[1])
            val notice = ConversationCoordinator.operationNotice.value!!.message
            assertTrue(notice.contains("车") && notice.contains("负二层") && notice.contains("负三层"))
        } finally { folder.deleteRecursively() }
    }

    @Test fun unchangedLocationCannotReportSuccess() {
        val target = JSONObject().put("category", "item").put("items", JSONArray()
            .put(JSONObject().put("name", "车").put("location", "负三层")))
        val patch = JSONObject().put("itemLocations", JSONArray()
            .put(JSONObject().put("name", "车").put("location", "负三层")))
        assertTrue(runCatching { CardPatchApplier.apply(target, patch) }.isFailure)
    }
}
