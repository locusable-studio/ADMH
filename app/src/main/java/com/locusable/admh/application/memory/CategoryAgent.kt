package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.application.agent.StructuredResultTool
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.prompts.AppPrompts
import com.locusable.admh.tools.JsonSchema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal fun List<JournalCategory>.categoryInput() = JSONArray(sortedBy { it.id }.map {
    JSONObject().put("id",it.id).put("name",it.name).put("description",it.description)
})

internal fun JSONObject.categoryIds(known: List<JournalCategory>): Set<String> = getJSONArray("category_ids").let { arr ->
    List(arr.length(),arr::getString).toSet().also { ids ->
        require(known.map { it.id }.containsAll(ids)) { "category_ids 只能使用分类目录提供的 ID" }
    }
}

internal fun categoryIconSchema() = JsonSchema.string(*CategoryIcons.all.map { it.key }.toTypedArray())
internal fun categoryIconCatalog() = JSONArray(CategoryIcons.all.map {
    JSONObject().put("icon_key",it.key).put("meaning",it.hints)
})

internal object CategoryAgent {
    private fun input(data: JSONObject) = JSONArray().put(JSONObject().put("role","user").put("content",data.toString()))

    suspend fun suggest(context: Context, description: String) = withContext(Dispatchers.IO) {
        val version = AiSettings.changes.value
        val tool = StructuredResultTool("suggest_category","按分类描述推荐名称和图标。",
            AppPrompts.Journal.suggestCategory,JsonSchema.obj("name" to JsonSchema.string().put("maxLength",40),
                "icon_key" to categoryIconSchema())) { result ->
            val title = result.getString("name").trim()
            require(title.length in 1..40)
            title to CategoryIcons.byKey(result.getString("icon_key")).key
        }
        val data = JSONObject().put("icons",categoryIconCatalog()).put("description",description)
        runTaskAgent(AiSettings.load(context),input(data),tool).also { check(version==AiSettings.changes.value) }
    }

    // A preview never writes. Recheck the category, exclusions and revisions when the selection is applied.
    suspend fun preview(context: Context, category: JournalCategory, progress: (Int) -> Unit): List<JournalBlock> {
        val version = AiSettings.changes.value
        val config = AiSettings.load(context)
        val records = SessionStore.readSnapshot(context) { db ->
            check(category in JournalCategories.list(db))
            JournalStore.blocks(db,category=category.id,unassigned=true,limit=Int.MAX_VALUE)
        }
        val matches = mutableListOf<JournalBlock>()
        var start = 0
        while (start<records.size) {
            check(AiSettings.changes.value==version)
            val next = records.subList(start,minOf(start+24,records.size))
            var chars = 0
            val slice = next.takeWhile { row ->
                chars += row.title.length + row.body.length
                row === next.first() || chars<=12000
            }
            processSummaryPrefix(slice.size) { size ->
                val batch = slice.take(size)
                val data = JSONObject().put("categories",listOf(category).categoryInput())
                    .put("entries",JSONArray(batch.map { r ->
                        JSONObject().put("id",r.id).put("parent",r.parent).put("title",r.title).put("body",r.body)
                    }))
                val tool = StructuredResultTool("review_category","选择符合分类描述的日记。",
                    AppPrompts.Journal.reviewCategory,JsonSchema.obj("ids" to JsonSchema.array(JsonSchema.string()))) { result ->
                    val arr = result.getJSONArray("ids")
                    val ids = List(arr.length(),arr::getString).toSet()
                    require(batch.map { it.id }.containsAll(ids))
                    batch.filter { it.id in ids }
                }
                val found = withContext(Dispatchers.IO) { runTaskAgent(config,input(data),tool) }
                check(version==AiSettings.changes.value)
                matches.addAll(found)
                start += size
                progress(start)
            }
        }
        return matches
    }
}
