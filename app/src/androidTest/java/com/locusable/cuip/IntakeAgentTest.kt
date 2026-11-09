package com.locusable.cuip

import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.ai.IntakeVerdict
import com.locusable.cuip.ai.IntakeAgent
import com.locusable.cuip.ai.IntakeRetrieval
import com.locusable.cuip.data.RecordingStore
import kotlinx.coroutines.runBlocking
import com.locusable.cuip.ai.CardMemory
import com.locusable.cuip.ai.ContentAnalysis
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
            val oldId = RecordingStore.save(context, floatArrayOf(0.1f), "胶卷相机放在玄关")!!
            RecordingStore.update(context, oldId) {
                it.put("aiState", "ready").put("category", "item")
                    .put("items", org.json.JSONArray("""[{"name":"胶卷相机","location":"玄关"}]"""))
            }
            RecordingStore.archive(context, oldId)
            assertTrue(IntakeRetrieval.search(context, "上次那台相机", "").isEmpty())
            RecordingStore.update(context, oldId) { it.put("archived", false).getJSONArray("items").getJSONObject(0).put("archived", false) }
            val source = "上次那台相机现在放在书柜"
            val id = RecordingStore.save(context, floatArrayOf(0.1f), source)!!
            RecordingStore.update(context, id) { it.put("aiState", "pending") }
            val pending = RecordingStore.get(context, id)!!
            val commands = ArrayDeque(listOf(
                """{"tool":"search","query":"相机"}""",
                JSONObject(stage(source)).put("memoryId", oldId).put("reference", "上次那台相机").toString(),
                """{"tool":"finish"}""",
            ))
            val drafts = IntakeAgent(next = { commands.removeFirst() },
                search = { query -> IntakeRetrieval.search(context, query, id) },
                extract = { _, memory ->
                    assertEquals(oldId, memory?.id)
                    val reply = """{"items":[{"name":"胶卷相机","location":"书柜"}]}"""
                    assertEquals("胶卷相机", ContentAnalysis.parseItems(reply, source, memory).single().name)
                    assertTrue(runCatching { ContentAnalysis.parseItems(reply.replace("书柜", "玄关"), source, memory) }.isFailure)
                    JSONObject(reply).put("category", "item")
                },
                review = { _, cards, memories ->
                    assertEquals(oldId, memories.single().id)
                    assertEquals(oldId, cards.single().getJSONObject("memoryReference").getString("id"))
                    IntakeVerdict("complete", "none")
                },
            ).run(source)
            val acceptedId = RecordingStore.save(context, floatArrayOf(0.1f), source)!!
            RecordingStore.update(context, acceptedId) { it.put("aiState", "pending") }
            assertTrue(RecordingStore.commitIntake(context, RecordingStore.get(context, acceptedId)!!, drafts))
            assertEquals("书柜", RecordingStore.get(context, acceptedId)!!.items.single().location)
            RecordingStore.archive(context, oldId)
            assertTrue(runCatching { RecordingStore.commitIntake(context, pending, drafts) }.isFailure)
            assertFalse(RecordingStore.get(context, id)!!.intakeComplete)
            RecordingStore.archive(context, acceptedId)
            val archivedOnly = ArrayDeque(listOf(
                """{"tool":"search","query":"相机"}""", stage(source), """{"tool":"finish"}""",
            ))
            val waiting = IntakeAgent(next = { archivedOnly.removeFirst() },
                search = { query -> IntakeRetrieval.search(context, query, id) },
                extract = { text, _ -> draft(text) },
                review = { _, _, memories -> assertTrue(memories.isEmpty()); IntakeVerdict("clarify", "reference") },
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
        assertEquals(3, calls)
    }

    @Test fun ambiguousReminderAsksForDateBeforeItCanBecomeANote() = runBlocking {
        val commands = ArrayDeque(listOf(stage("那一天提醒我还钱。"), "{\"tool\":\"finish\"}"))
        val result = IntakeAgent(
            next = { commands.removeFirst() },
            search = { emptyList() }, extract = { text, _ -> draft(text) },
            review = { _, _, _ -> IntakeVerdict("clarify", "time") },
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
        val id = RecordingStore.save(context, floatArrayOf(0.1f), "甲，乙")!!
        try {
            RecordingStore.update(context, id) { it.put("aiState", "pending") }
            val source = RecordingStore.get(context, id)!!
            assertTrue(RecordingStore.commitIntake(context, source, listOf(draft("甲，"), draft("乙"))))
            assertFalse(RecordingStore.commitIntake(context, source, listOf(draft("甲，"), draft("乙"))))
            val cards = RecordingStore.list(context).filter { it.sourceId == id }
            assertEquals(2, cards.size)
            assertTrue(cards.all { it.audio == source.audio && it.sourceText == "甲，乙" && it.vectorEligible })
            assertFalse(cards.any { it.id == id })
            RecordingStore.archive(context, cards[0].id)
            assertTrue(RecordingStore.get(context, cards[0].id)!!.archived)
            assertFalse(RecordingStore.get(context, cards[1].id)!!.archived)
            assertTrue(RecordingStore.setColor(context, cards[1].id, 8))
            assertEquals(8, RecordingStore.get(context, cards[1].id)!!.colorIndex)
            RecordingStore.delete(context, cards[0].id)
            assertTrue(source.audio.exists())
            assertNull(RecordingStore.get(context, cards[0].id))
            assertEquals(1, RecordingStore.list(context).count { it.sourceId == id })
            RecordingStore.delete(context, cards[1].id)
            assertFalse(source.audio.exists())
            assertFalse(RecordingStore.list(context).any { it.sourceId == id })
        } finally { RecordingStore.delete(context, id) }
    }

    @Test fun staleOrIncompleteCommitCannotReplaceSource() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = RecordingStore.save(context, floatArrayOf(0.1f), "甲，乙")!!
        try {
            RecordingStore.update(context, id) { it.put("aiState", "pending") }
            val source = RecordingStore.get(context, id)!!
            assertTrue(runCatching { RecordingStore.commitIntake(context, source, listOf(draft("甲，"))) }.isFailure)
            RecordingStore.archive(context, id)
            assertFalse(RecordingStore.commitIntake(context, source, listOf(draft("甲，"), draft("乙"))))
            assertEquals("甲，乙", RecordingStore.get(context, id)!!.text)
        } finally { RecordingStore.delete(context, id) }
    }

    @Test fun singleCardKeepsIdentity() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = RecordingStore.save(context, floatArrayOf(0.1f), "甲")!!
        try {
            RecordingStore.update(context, id) { it.put("aiState", "pending") }
            val expected = RecordingStore.get(context, id)!!
            RecordingStore.setColor(context, id, 8)
            assertTrue(RecordingStore.commitIntake(context, expected, listOf(draft("甲"))))
            assertEquals(id, RecordingStore.list(context).single { it.sourceId == id }.id)
            assertEquals(8, RecordingStore.get(context, id)!!.colorIndex)
        } finally { RecordingStore.delete(context, id) }
    }

    @Test fun sourceActionsArrivingAfterSplitApplyToAllSurvivingCards() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = RecordingStore.save(context, floatArrayOf(0.1f), "甲，乙")!!
        try {
            RecordingStore.update(context, id) { it.put("aiState", "pending") }
            assertTrue(RecordingStore.commitIntake(context, RecordingStore.get(context, id)!!, listOf(draft("甲，"), draft("乙"))))
            assertTrue(RecordingStore.setColor(context, id, 8))
            assertTrue(RecordingStore.list(context).filter { it.sourceId == id }.all { it.colorIndex == 8 })
            RecordingStore.archive(context, id)
            val cards = RecordingStore.list(context).filter { it.sourceId == id }
            assertEquals(2, cards.size)
            assertTrue(cards.all { it.archived && it.revision == 1 })
            assertTrue(RecordingStore.indexedSearch(context, "甲", "").first.none { it.sourceId == id })
        } finally { RecordingStore.delete(context, id) }
    }

    @Test fun sharedSourceReminderDeliveryDoesNotChangeSibling() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("liveReminder") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = RecordingStore.save(context, FloatArray(160) { 0.1f }, "提醒喝水。笔记。")!!
        try {
            RecordingStore.update(context, id) { it.put("aiState", "pending") }
            val due = System.currentTimeMillis() - 1000
            val todo = draft("提醒喝水。").put("category", "todo").put("reminderText", "喝水")
                .put("reminderAt", due).put("reminderState", "scheduled")
            RecordingStore.commitIntake(context, RecordingStore.get(context, id)!!, listOf(todo, draft("笔记。")))
            RecordingStore.deliverReminder(context, "$id-c0", due)
            assertEquals("delivered", RecordingStore.get(context, "$id-c0")!!.reminderState)
            assertEquals("note", RecordingStore.get(context, "$id-c1")!!.category)
            assertEquals("none", RecordingStore.get(context, "$id-c1")!!.reminderState)
            val revision = RecordingStore.get(context, "$id-c0")!!.revision
            RecordingStore.deliverReminder(context, "$id-c0", due)
            assertEquals(revision, RecordingStore.get(context, "$id-c0")!!.revision)
        } finally { RecordingStore.delete(context, id) }
    }

    @Test fun multiCardExportContainsOneAudioAndAllCardMetadata() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = RecordingStore.save(context, floatArrayOf(0.1f), "甲，乙")!!
        try {
            RecordingStore.update(context, id) { it.put("aiState", "pending") }
            RecordingStore.commitIntake(context, RecordingStore.get(context, id)!!, listOf(draft("甲，"), draft("乙")))
            val output = java.io.ByteArrayOutputStream()
            RecordingStore.exportAll(context, output)
            val entries = mutableMapOf<String, ByteArray>()
            java.util.zip.ZipInputStream(output.toByteArray().inputStream()).use { zip ->
                while (true) { val entry = zip.nextEntry ?: break; entries[entry.name] = zip.readBytes() }
            }
            assertEquals(1, entries.keys.count { it.startsWith(id) && it.endsWith(".wav") })
            val root = JSONObject(entries.getValue("$id.json").toString(Charsets.UTF_8))
            assertEquals("甲，乙", root.getString("text"))
            assertEquals(2, root.getJSONArray("cards").length())
        } finally { RecordingStore.delete(context, id) }
    }

    @Test fun configuredModelsProduceMultipleCardsThroughWorker() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("liveAi") == "true")
        val context = instrumentation.targetContext
        org.junit.Assume.assumeTrue("No verified AI configuration on emulator", com.locusable.cuip.ai.AiSettings.ready(context))
        val id = RecordingStore.save(context, FloatArray(160) { 0.1f }, "午饭花了35元。十分钟后提醒我买药。")!!
        try {
            com.locusable.cuip.ai.AnalysisWorker.enqueue(context, id)
            kotlinx.coroutines.withTimeout(270_000) {
                while (RecordingStore.get(context, id)!!.aiState == "pending") kotlinx.coroutines.delay(300)
            }
            val source = RecordingStore.get(context, id)!!
            assertEquals(source.aiError, "ready", source.aiState)
            val cards = RecordingStore.list(context).filter { it.sourceId == id }
            assertEquals(2, cards.size)
            assertEquals(setOf("ledger", "todo"), cards.map { it.category }.toSet())
            assertEquals(0, "35".toBigDecimal().compareTo(cards.single { it.category == "ledger" }.ledgerEntry!!.amount.toBigDecimal()))
            assertEquals("scheduled", cards.single { it.category == "todo" }.reminderState)
        } finally { RecordingStore.delete(context, id) }
    }

    @Test fun configuredModelsResolveItemFromActiveMemory() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("liveAi") == "true")
        val context = instrumentation.targetContext
        org.junit.Assume.assumeTrue(com.locusable.cuip.ai.AiSettings.ready(context))
        val oldId = RecordingStore.save(context, floatArrayOf(0.1f), "银色胶卷相机放在玄关")!!
        val id = RecordingStore.save(context, floatArrayOf(0.1f), "上次那台胶卷相机现在放在书柜里。")!!
        try {
            RecordingStore.update(context, oldId) {
                it.put("aiState", "ready").put("category", "item")
                    .put("items", org.json.JSONArray("""[{"name":"银色胶卷相机","location":"玄关"}]"""))
            }
            com.locusable.cuip.ai.AnalysisWorker.enqueue(context, id)
            kotlinx.coroutines.withTimeout(100_000) {
                while (RecordingStore.get(context, id)!!.aiState == "pending") kotlinx.coroutines.delay(250)
            }
            val result = RecordingStore.get(context, id)!!
            assertEquals(result.aiError, "ready", result.aiState)
            assertEquals("item", result.category)
            assertEquals("银色胶卷相机", result.items.single().name)
            assertTrue(result.items.single().location.contains("书柜"))
            assertEquals(oldId, com.locusable.cuip.data.RecordingDatabase.get(context).read(id)!!
                .getJSONObject("memoryReference").getString("id"))
        } finally {
            RecordingStore.delete(context, id)
            RecordingStore.delete(context, oldId)
        }
    }

    @Test fun retrievalHandlesChineseTermsAndNonNormalizedVectors() {
        assertTrue(IntakeRetrieval.terms("我的护照").contains("护照"))
        assertEquals(1.0, IntakeRetrieval.cosine(floatArrayOf(2f, 0f), floatArrayOf(3f, 0f)), 0.00001)
        assertEquals(0.0, IntakeRetrieval.cosine(floatArrayOf(0f), floatArrayOf(0f)), 0.00001)
    }
}
