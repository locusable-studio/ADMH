package com.locusable.admh.application.memory

import com.locusable.admh.domain.memory.MEMORY_REQUESTS_PER_BATCH
import android.content.Context
import androidx.work.*
import com.locusable.admh.ai.*
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.application.intake.DraftPreparer
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.memory.SummaryBatch
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal object MemoryExtractionSkill {
    private val comparisonFields = listOf(
        "title", "text", "noteText", "category", "memorySources", "createdAt", "updatedAt", "zoneId",
        "reminderText", "reminderAt", "suggestedReminderAt", "reminderState", "timeEvidence",
        "ledgerEntry", "measurementEntry",
    )

    internal fun comparisonCard(id: String, root: JSONObject): JSONObject = JSONObject().put("id", id).apply {
        for (field in comparisonFields) {
            root.opt(field)?.takeUnless { it == JSONObject.NULL }?.let { put(field, it) }
        }
        root.optJSONArray("items")?.let { items ->
            put("items", JSONArray().apply {
                for (index in 0 until items.length()) {
                    val item = items.optJSONObject(index) ?: continue
                    put(JSONObject().put("name", item.opt("name")).put("location", item.opt("location")))
                }
            })
        }
    }

    suspend fun summarize(context: Context, batch: SummaryBatch, config: AiConfig,
        collectionPreferences: String,
        execution: TaskExecution<List<JSONObject>> = TaskExecution(),
        request: suspend (AiConfig, AiProfile, JSONObject) -> String = ResponsesClient::request): List<JSONObject> {
        val memories = JSONArray(batch.input)
        val byId = (0 until memories.length()).map { memories.getJSONObject(it) }.associateBy { it.getString("id") }
        val day = com.locusable.admh.domain.memory.MemoryCardBatch.day(byId.values.minOf { it.getLong("started_at") })
        require(byId.values.all { day.contains(it.getLong("started_at")) })
        val existing = com.locusable.admh.data.session.SessionStore.locked(context) { db ->
            val storage = com.locusable.admh.data.RecordStorage.database(context)
            var budget = 20_000
            val ids = db.rawQuery("""SELECT id FROM recording
                WHERE createdAt>=? AND createdAt<? AND COALESCE(archived,0)=0 AND COALESCE(deleted,0)=0
                AND aiState='ready' AND COALESCE(json_extract(details,'$.conversationOnly'),0)=0
                AND COALESCE(reminderState,'') NOT IN ('done','completed')
                AND COALESCE(json_extract(details,'$.summaryId'),'')!=''
                AND NOT EXISTS (SELECT 1 FROM card WHERE source_id=recording.id)
                ORDER BY createdAt DESC,id DESC LIMIT 100""",
                arrayOf(day.start.toString(), day.end.toString())).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
            ids.mapNotNull { id ->
                val root = storage.read(id) ?: return@mapNotNull null
                val size = root.toString().length
                if (size > budget) return@mapNotNull null
                budget -= size
                id to root
            }.toMap()
        }
        val input = JSONArray().put(JSONObject().put("role", "user").put("content", batch.input))
        input.put(JSONObject().put("role", "user").put("content",
            JSONObject().put("existing_cards", JSONArray(existing.map { (id, root) -> comparisonCard(id, root) })).toString()))
        val skill = MemoryExtractionTool(byId, existing) { text, draft, startedAt ->
            DraftPreparer.prepare(context, CardRecord("source", File("unused"), text, startedAt), draft)
        }
        return runTaskAgent(config, input, skill, context = mapOf("sources" to memories,
            "existing_cards" to JSONArray(existing.map { (id, root) -> JSONObject(root.toString()).put("id", id) })),
            execution = execution.copy(maxRequests = MEMORY_REQUESTS_PER_BATCH),
            trailingInput = MemorySkillPrompts.collectionPreferenceInput(collectionPreferences), request = request)
    }
}
