package com.locusable.cuip

import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.agent.IntakeAgent
import com.locusable.cuip.agent.IntakeVerdict
import com.locusable.cuip.ai.AiSettings
import com.locusable.cuip.application.intake.IntakeCommitter
import com.locusable.cuip.application.intake.IntakeWorker
import com.locusable.cuip.application.reminders.ReminderDelivery
import com.locusable.cuip.data.CardRepository
import com.locusable.cuip.data.RecordingDatabase
import com.locusable.cuip.data.memory.CardMemoryRepository
import com.locusable.cuip.domain.card.CardExtractionParser
import com.locusable.cuip.domain.memory.CardMemory
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IntakeAgentTest {
    private fun stage(text: String) = JSONObject().put("tool", "stage").put("text", text).toString()
    private fun draft(text: String) = JSONObject().put("text", text).put("category", "note")

    @Test fun modelSeesToolResultsAndCorrectsOmissionsAndDuplicates() = runBlocking {
        val commands = ArrayDeque(listOf(
            stage("乙"), stage("甲，"), stage("甲，"), """{"tool":"finish"}""",
            stage("乙"), """{"tool":"finish"}"""))
        var errors = 0
        var extractions = 0
        val result = IntakeAgent(review = { _, _, _ -> IntakeVerdict("complete", "none") }, next = { history ->
            if (history.length() > 1 && history.getJSONObject(history.length() - 1).getString("content").contains("error")) errors++
            commands.removeFirst()
        }, search = { emptyList() }, extract = { text, _ -> extractions++; draft(text) }).run("甲，乙")
        assertEquals(3, errors)
        assertEquals(2, extractions)
        assertEquals(listOf("甲，", "乙"), result.map { it.getString("text") })
    }

    @Test fun searchIsAnOptionalModelChosenToolAndDoesNotCreateDrafts() = runBlocking {
        val commands = ArrayDeque(listOf("""{"tool":"search","query":"护照"}""", stage("护照在包里"), """{"tool":"finish"}"""))
        var searches = 0
        val result = IntakeAgent(review = { _, _, _ -> IntakeVerdict("complete", "none") }, next = { commands.removeFirst() }, search = {
            searches++; listOf(CardMemory("past-card", 0, "历史原文", "note", 0))
        }, extract = { text, _ -> draft(text) }).run("护照在包里")
        assertEquals(1, searches)
        assertEquals(1, result.size)
    }

    @Test fun recalledCardSuppliesIdentityButNotOldLocationAndMustStillExistAtCommit() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(), "card-memory-").toFile()
        val context = object : android.content.ContextWrapper(base) { override fun getFilesDir() = folder }
        try {
            val oldId = CardRepository.save(context, floatArrayOf(0.1f), "胶卷相机放在玄关")!!
            CardRepository.update(context, oldId) {
                it.put("aiState", "ready").put("category", "item")
                    .put("items", org.json.JSONArray("""[{"name":"胶卷相机","location":"玄关"}]"""))
            }
            CardRepository.archive(context, oldId)
            assertTrue(CardMemoryRepository.search(context, "上次那台相机", "").isEmpty())
            CardRepository.update(context, oldId) { it.put("archived", false).getJSONArray("items").getJSONObject(0).put("archived", false) }
            val source = "上次那台相机现在放在书柜"
            val id = CardRepository.save(context, floatArrayOf(0.1f), source)!!
            CardRepository.update(context, id) { it.put("aiState", "pending") }
            val pending = CardRepository.get(context, id)!!
            val commands = ArrayDeque(listOf(
                """{"tool":"search","query":"相机"}""",
                JSONObject(stage(source)).put("memoryId", oldId).put("reference", "上次那台相机").toString(),
                """{"tool":"finish"}""",
            ))
            val drafts = IntakeAgent(next = { commands.removeFirst() },
                search = { query -> CardMemoryRepository.search(context, query, id) },
                extract = { _, memory ->
                    assertEquals(oldId, memory?.id)
                    val reply = """{"items":[{"name":"胶卷相机","location":"书柜"}]}"""
                    assertEquals("胶卷相机", CardExtractionParser.parseItems(reply, source, memory).single().name)
                    assertTrue(runCatching { CardExtractionParser.parseItems(reply.replace("书柜", "玄关"), source, memory) }.isFailure)
                    JSONObject(reply).put("category", "item")
                },
                review = { _, cards, memories ->
                    assertEquals(oldId, memories.single().id)
                    assertEquals(oldId, cards.single().getJSONObject("memoryReference").getString("id"))
                    IntakeVerdict("complete", "none")
                },
            ).run(source)
            val acceptedId = CardRepository.save(context, floatArrayOf(0.1f), source)!!
            CardRepository.update(context, acceptedId) { it.put("aiState", "pending") }
            assertTrue(IntakeCommitter.commitIntake(context, CardRepository.get(context, acceptedId)!!, drafts))
            assertEquals("书柜", CardRepository.get(context, acceptedId)!!.items.single().location)
            CardRepository.archive(context, oldId)
            assertTrue(runCatching { IntakeCommitter.commitIntake(context, pending, drafts) }.isFailure)
            assertFalse(CardRepository.get(context, id)!!.intakeComplete)
            CardRepository.archive(context, acceptedId)
            val archivedOnly = ArrayDeque(listOf(
                """{"tool":"search","query":"相机"}""", stage(source), """{"tool":"finish"}""",
            ))
            val waiting = IntakeAgent(next = { archivedOnly.removeFirst() },
                search = { query -> CardMemoryRepository.search(context, query, id) },
                extract = { text, _ -> draft(text) },
                review = { _, _, memories -> assertTrue(memories.isEmpty()); IntakeVerdict("clarify", "reference", question = "指的是哪张卡片？") },
            ).run(source).single()
            assertEquals("needs_confirmation", waiting.getString("aiState"))
            assertEquals("reference", waiting.getJSONObject("intakeReview").getString("issue"))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun invalidCommandsTerminateWithoutUnboundedCalls() = runBlocking {
        var calls = 0
        val result = runCatching { IntakeAgent(review = { _, _, _ -> IntakeVerdict("complete", "none") }, next = { calls++; "not JSON" }, search = { emptyList() }, extract = { text, _ -> draft(text) }).run("原文") }
        assertTrue(result.isFailure)
        assertEquals(24, calls)
    }

    @Test fun ambiguousReminderAsksForDateBeforeItCanBecomeANote() = runBlocking {
        val commands = ArrayDeque(listOf(stage("那一天提醒我还钱。"), "{\"tool\":\"finish\"}"))
        val result = IntakeAgent(
            next = { commands.removeFirst() },
            search = { emptyList() }, extract = { text, _ -> draft(text) },
            review = { _, _, _ -> IntakeVerdict("clarify", "time", question = "哪一天几点？") },
        ).run("那一天提醒我还钱。").single()
        assertEquals("needs_confirmation", result.getString("aiState"))
        assertEquals("time", result.getJSONObject("intakeReview").getString("issue"))
    }

    @Test fun networkFailurePropagatesForWorkerRetry() = runBlocking {
        var calls = 0
        val result = runCatching { IntakeAgent(review = { _, _, _ -> IntakeVerdict("complete", "none") }, next = { calls++; stage("原文") }, search = { emptyList() }, extract = { _, _ -> throw java.io.IOException("offline") }).run("原文") }
        assertTrue(result.exceptionOrNull() is java.io.IOException)
        assertEquals(1, calls)
    }

    @Test fun atomicCommitSharesAudioAndSupportsIndependentMutationAndDeletion() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = CardRepository.save(context, floatArrayOf(0.1f), "甲，乙")!!
        try {
            CardRepository.update(context, id) { it.put("aiState", "pending") }
            val source = CardRepository.get(context, id)!!
            assertTrue(IntakeCommitter.commitIntake(context, source, listOf(draft("甲，"), draft("乙"))))
            assertFalse(IntakeCommitter.commitIntake(context, source, listOf(draft("甲，"), draft("乙"))))
            val cards = CardRepository.list(context).filter { it.sourceId == id }
            assertEquals(2, cards.size)
            assertTrue(cards.all { it.audio == source.audio && it.sourceText == "甲，乙" && it.vectorEligible })
            assertFalse(cards.any { it.id == id })
            CardRepository.archive(context, cards[0].id)
            assertTrue(CardRepository.get(context, cards[0].id)!!.archived)
            assertFalse(CardRepository.get(context, cards[1].id)!!.archived)
            assertTrue(CardRepository.setColor(context, cards[1].id, 8))
            assertEquals(8, CardRepository.get(context, cards[1].id)!!.colorIndex)
            CardRepository.delete(context, cards[0].id)
            assertTrue(source.audio.exists())
            assertNull(CardRepository.get(context, cards[0].id))
            assertEquals(1, CardRepository.list(context).count { it.sourceId == id })
            CardRepository.delete(context, cards[1].id)
            assertFalse(source.audio.exists())
            assertFalse(CardRepository.list(context).any { it.sourceId == id })
        } finally { CardRepository.delete(context, id) }
    }

    @Test fun staleOrIncompleteCommitCannotReplaceSource() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = CardRepository.save(context, floatArrayOf(0.1f), "甲，乙")!!
        try {
            CardRepository.update(context, id) { it.put("aiState", "pending") }
            val source = CardRepository.get(context, id)!!
            assertTrue(runCatching { IntakeCommitter.commitIntake(context, source, listOf(draft("甲，"))) }.isFailure)
            CardRepository.archive(context, id)
            assertFalse(IntakeCommitter.commitIntake(context, source, listOf(draft("甲，"), draft("乙"))))
            assertEquals("甲，乙", CardRepository.get(context, id)!!.text)
        } finally { CardRepository.delete(context, id) }
    }

    @Test fun singleCardKeepsIdentity() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = CardRepository.save(context, floatArrayOf(0.1f), "甲")!!
        try {
            CardRepository.update(context, id) { it.put("aiState", "pending") }
            val expected = CardRepository.get(context, id)!!
            CardRepository.setColor(context, id, 8)
            assertTrue(IntakeCommitter.commitIntake(context, expected, listOf(draft("甲"))))
            assertEquals(id, CardRepository.list(context).single { it.sourceId == id }.id)
            assertEquals(8, CardRepository.get(context, id)!!.colorIndex)
        } finally { CardRepository.delete(context, id) }
    }

    @Test fun sourceActionsArrivingAfterSplitApplyToAllSurvivingCards() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = CardRepository.save(context, floatArrayOf(0.1f), "甲，乙")!!
        try {
            CardRepository.update(context, id) { it.put("aiState", "pending") }
            assertTrue(IntakeCommitter.commitIntake(context, CardRepository.get(context, id)!!, listOf(draft("甲，"), draft("乙"))))
            assertTrue(CardRepository.setColor(context, id, 8))
            assertTrue(CardRepository.list(context).filter { it.sourceId == id }.all { it.colorIndex == 8 })
            CardRepository.archive(context, id)
            val cards = CardRepository.list(context).filter { it.sourceId == id }
            assertEquals(2, cards.size)
            assertTrue(cards.all { it.archived && it.revision == 1 })
            assertTrue(CardRepository.indexedSearch(context, "甲", "").first.none { it.sourceId == id })
        } finally { CardRepository.delete(context, id) }
    }

    @Test fun sharedSourceReminderDeliveryDoesNotChangeSibling() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("liveReminder") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = CardRepository.save(context, FloatArray(160) { 0.1f }, "提醒喝水。笔记。")!!
        try {
            CardRepository.update(context, id) { it.put("aiState", "pending") }
            val due = System.currentTimeMillis() - 1000
            val todo = draft("提醒喝水。").put("category", "todo").put("reminderText", "喝水")
                .put("reminderAt", due).put("reminderState", "scheduled")
            IntakeCommitter.commitIntake(context, CardRepository.get(context, id)!!, listOf(todo, draft("笔记。")))
            ReminderDelivery.deliver(context, "$id-c0", due)
            assertEquals("delivered", CardRepository.get(context, "$id-c0")!!.reminderState)
            assertEquals("note", CardRepository.get(context, "$id-c1")!!.category)
            assertEquals("none", CardRepository.get(context, "$id-c1")!!.reminderState)
            val revision = CardRepository.get(context, "$id-c0")!!.revision
            ReminderDelivery.deliver(context, "$id-c0", due)
            assertEquals(revision, CardRepository.get(context, "$id-c0")!!.revision)
        } finally { CardRepository.delete(context, id) }
    }

    @Test fun multiCardExportContainsOneAudioAndAllCardMetadata() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = CardRepository.save(context, floatArrayOf(0.1f), "甲，乙")!!
        try {
            CardRepository.update(context, id) { it.put("aiState", "pending") }
            IntakeCommitter.commitIntake(context, CardRepository.get(context, id)!!, listOf(draft("甲，"), draft("乙")))
            val output = java.io.ByteArrayOutputStream()
            CardRepository.exportAll(context, output)
            val entries = mutableMapOf<String, ByteArray>()
            java.util.zip.ZipInputStream(output.toByteArray().inputStream()).use { zip ->
                while (true) { val entry = zip.nextEntry ?: break; entries[entry.name] = zip.readBytes() }
            }
            assertEquals(1, entries.keys.count { it.startsWith(id) && it.endsWith(".wav") })
            val root = JSONObject(entries.getValue("$id.json").toString(Charsets.UTF_8))
            assertEquals("甲，乙", root.getString("text"))
            assertEquals(2, root.getJSONArray("cards").length())
        } finally { CardRepository.delete(context, id) }
    }

    @Test fun configuredModelsProduceMultipleCardsThroughWorker() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("liveAi") == "true")
        val context = instrumentation.targetContext
        org.junit.Assume.assumeTrue("No verified AI configuration on emulator", AiSettings.ready(context))
        val id = CardRepository.save(context, FloatArray(160) { 0.1f }, "午饭花了35元。十分钟后提醒我买药。")!!
        try {
            IntakeWorker.enqueue(context, id)
            kotlinx.coroutines.withTimeout(270_000) {
                while (CardRepository.get(context, id)!!.aiState == "pending") kotlinx.coroutines.delay(300)
            }
            val source = CardRepository.get(context, id)!!
            assertEquals(source.aiError, "ready", source.aiState)
            val cards = CardRepository.list(context).filter { it.sourceId == id }
            assertEquals(2, cards.size)
            assertEquals(setOf("ledger", "todo"), cards.map { it.category }.toSet())
            assertEquals(0, "35".toBigDecimal().compareTo(cards.single { it.category == "ledger" }.ledgerEntry!!.amount.toBigDecimal()))
            assertEquals("scheduled", cards.single { it.category == "todo" }.reminderState)
        } finally { CardRepository.delete(context, id) }
    }

    @Test fun configuredModelsResolveItemFromActiveMemory() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("liveAi") == "true")
        val context = instrumentation.targetContext
        org.junit.Assume.assumeTrue(AiSettings.ready(context))
        val oldId = CardRepository.save(context, floatArrayOf(0.1f), "银色胶卷相机放在玄关")!!
        val id = CardRepository.save(context, floatArrayOf(0.1f), "上次那台胶卷相机现在放在书柜里。")!!
        try {
            CardRepository.update(context, oldId) {
                it.put("aiState", "ready").put("category", "item")
                    .put("items", org.json.JSONArray("""[{"name":"银色胶卷相机","location":"玄关"}]"""))
            }
            IntakeWorker.enqueue(context, id)
            kotlinx.coroutines.withTimeout(100_000) {
                while (CardRepository.get(context, id)!!.aiState == "pending") kotlinx.coroutines.delay(250)
            }
            val result = CardRepository.get(context, id)!!
            assertEquals(result.aiError, "ready", result.aiState)
            assertEquals("item", result.category)
            assertEquals("银色胶卷相机", result.items.single().name)
            assertTrue(result.items.single().location.contains("书柜"))
            assertEquals(oldId, RecordingDatabase.get(context).read(id)!!
                .getJSONObject("memoryReference").getString("id"))
        } finally {
            CardRepository.delete(context, id)
            CardRepository.delete(context, oldId)
        }
    }

    @Test fun retrievalHandlesChineseTermsAndNonNormalizedVectors() {
        assertTrue(CardMemoryRepository.terms("我的护照").contains("护照"))
        assertEquals(1.0, CardMemoryRepository.cosine(floatArrayOf(2f, 0f), floatArrayOf(3f, 0f)), 0.00001)
        assertEquals(0.0, CardMemoryRepository.cosine(floatArrayOf(0f), floatArrayOf(0f)), 0.00001)
    }
}
