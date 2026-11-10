package com.locusable.cuip

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.agent.IntakeAgent
import com.locusable.cuip.agent.IntakeVerdict
import com.locusable.cuip.agent.skill.ResolveIntentSkill
import com.locusable.cuip.ai.*
import com.locusable.cuip.application.intake.DraftPreparer
import com.locusable.cuip.application.intake.IntakeCommitter
import com.locusable.cuip.data.CardRepository
import com.locusable.cuip.domain.card.NoteText
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IntakeSkillsTest {
    @Test fun explicitSaveHonorsTypeAndNoteSkipsRedundantReview() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        for (category in listOf("note", "measurement")) {
            val folder = java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(), "save-intent-").toFile()
            val context = object : ContextWrapper(base) { override fun getFilesDir() = folder }
            try {
                val source = if (category == "note") "明天提醒我取快递\n保存为笔记" else "手机电量75%，保存为数值"
                val quote = if (category == "note") "保存为笔记" else "保存为数值"
                val id = CardRepository.save(context, floatArrayOf(0f), source)!!
                CardRepository.update(context, id) { it.put("aiState", "pending") }
                val pending = CardRepository.get(context, id)!!
                val data = if (category == "note") JSONObject().put("contentParts", JSONArray().put("明天提醒我取快递"))
                    else JSONObject().put("entry", JSONObject().put("metric", "手机电量").put("value", "75").put("unit", "%"))
                var reviews = 0
                val drafts = IntakeAgent(
                    next = {
                        JSONObject().put("tool", "submit").put("entries", JSONArray().put(JSONObject()
                            .put("text", source).put("operation", "create")
                            .put("intent", JSONObject().put("mode", "new").put("category", category).put("quote", quote))
                            .put("draft", JSONObject().put("category", category).put("data", data)))).toString()
                    },
                    search = { error("明确新建不能触发历史覆盖") },
                    prepare = { text, draft, memory -> DraftPreparer.prepare(context, pending.copy(text = text), draft, memory = memory) },
                    review = { _, _, _ -> reviews++; IntakeVerdict("complete", "none") }
                ).run(source)
                assertEquals(if (category == "note") 0 else 1, reviews)
                assertTrue(IntakeCommitter.commitIntake(context, pending, drafts))
                val saved = CardRepository.get(context, id)!!
                assertEquals(category, saved.category)
                if (category == "note") {
                    assertEquals("明天提醒我取快递", saved.text)
                    assertEquals(source, saved.sourceText)
                } else assertEquals("75", saved.measurementEntry!!.value)
            } finally { folder.deleteRecursively() }
        }
    }

    @Test fun localNoteEditPreservesChineseEmojiAndUnchangedTail() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(), "note-edit-").toFile()
        val context = object : ContextWrapper(base) { override fun getFilesDir() = folder }
        try {
            val original = "计划🚙\n地点：负一层\n" + "保留中文与换行\n".repeat(200)
            val id = CardRepository.save(context, floatArrayOf(0f), original)!!
            CardRepository.update(context, id) { it.put("aiState", "ready").put("category", "note") }
            val target = CardRepository.get(context, id)!!
            val source = "把笔记里的负一层改成负三层"
            val commandId = CardRepository.save(context, floatArrayOf(0f), source)!!
            CardRepository.update(context, commandId) { it.put("aiState", "pending") }
            val patch = JSONObject().put("textEdits", JSONArray().put(JSONObject().put("before", "负一层").put("after", "负三层")))
            val draft = JSONObject().put("category", "note").put("operation", "update").put("patch", patch)
                .put("text", source).put("sourceStart", 0).put("sourceEnd", source.length)
                .put("memoryReference", JSONObject().put("id", id).put("revision", target.revision).put("quote", "笔记"))
            assertTrue(IntakeCommitter.commitIntake(context, CardRepository.get(context, commandId)!!, listOf(draft)))
            val updated = CardRepository.get(context, id)!!
            assertEquals(target.text.replace("负一层", "负三层"), updated.text)
            assertEquals(target.sourceText, updated.sourceText)
            assertTrue(runCatching { NoteText.validate("坏\uD800", original) }.isFailure)
            assertTrue(runCatching { NoteText.validate("坏\uFFFD", original) }.isFailure)
        } finally { folder.deleteRecursively() }
    }

    @Test fun missingRequiredValueCanClarifyWithoutRetrying() = runBlocking {
        var calls = 0
        val result = IntakeAgent(next = {
            calls++
            JSONObject().put("tool", "clarify").put("issue", "other").put("question", "手机电量是多少？").toString()
        }, search = { error("不需要检索") }, review = { _, _, _ -> error("无草稿无需验收") })
            .run("记录手机电量，保存为数值")
        assertEquals(1, calls)
        assertEquals("needs_confirmation", result.single().getString("aiState"))
        assertEquals("手机电量是多少？", result.single().getJSONObject("intakeReview").getString("question"))
    }

    @Test fun explicitNewCannotBecomeUpdateOrDifferentType() {
        val draft = JSONObject().put("category", "note").put("operation", "update")
            .put("intent", JSONObject().put("mode", "new").put("category", "measurement").put("quote", "保存为数值"))
        assertTrue(runCatching { ResolveIntentSkill.validateDraft(draft) }.isFailure)
        draft.put("operation", "create")
        assertTrue(runCatching { ResolveIntentSkill.validateDraft(draft) }.isFailure)
    }
}
