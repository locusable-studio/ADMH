package com.locusable.admh.application.memory

import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.memory.BlockLinks
import com.locusable.admh.data.memory.JournalId
import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.JournalCategory
import com.locusable.admh.data.memory.JournalPage
import com.locusable.admh.data.memory.JournalWork
import com.locusable.admh.domain.memory.AudioTags
import com.locusable.admh.domain.memory.MemorySegment
import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/** Resolution is limited to the records actually shown in this request. */
internal class JournalRefs {
    private val keys = mutableMapOf<String,String>()
    private val codes = mutableMapOf<JournalId,MutableMap<String,String>>()

    fun include(db: SQLiteDatabase, type: JournalId, ids: Collection<String>) {
        val known = codes.getOrPut(type) { linkedMapOf() }
        for ((id,code) in type.codes(db,ids.filterNot(known::containsKey))) {
            known[id] = code
            keys[code] = id
        }
    }

    fun knownCode(type: JournalId, id: String) = codes[type]?.get(id)
    fun code(type: JournalId, id: String): String = checkNotNull(knownCode(type,id)) { "记录已变更，请重新读取" }
    fun resolve(type: JournalId, code: String): String =
        requireNotNull(keys[code]?.takeIf { code.startsWith(type.prefix) }) { "请使用本次提供的 ${type.prefix} 编号" }

    fun binding() = JSONObject(keys.toSortedMap()).toString()
}

internal class JournalInput(
    db: SQLiteDatabase,
    private val rows: List<MemorySegment>,
    history: JournalContext,
    pages: List<JournalPage>,
    private val categories: List<JournalCategory>,
    private val zone: ZoneId,
    private val carried: List<MemorySegment>,
    preceding: List<MemorySegment>,
) {
    private val evidence = history.evidence
    private val references = BlockLinks.outgoing(db,history.existing.keys,automaticOnly=false)
        .filter { it.target in history.existing }.groupBy({ it.source },{ it.target })
    private val refs = JournalRefs()
    private val writable = (rows + carried).mapTo(hashSetOf()) { require(it.eligibleForAi); it.id }
    private val recentRoots: List<String>

    init {
        val segments = rows + carried + preceding
        refs.include(db,JournalId.SOURCE,segments.map { it.id } + evidence.values.flatMap { it.takeLast(4) })
        refs.include(db,JournalId.BLOCK,history.existing.keys)
        refs.include(db,JournalId.PAGE,pages.map { it.id })
        refs.include(db,JournalId.CATEGORY,categories.map { it.id })
        refs.include(db,JournalId.SESSION,segments.map { it.sessionId } + history.lastSources.values.mapNotNull { it?.sessionId })
        refs.include(db,JournalId.SPEAKER,segments.mapNotNull { it.speaker.id })
        // The latest supporting speech can be much later than the meeting's first agenda item.
        val first = rows.first()
        recentRoots = history.families.values.mapNotNull { family ->
            val root = family.first()
            val last = history.lastSources[root.id] ?: return@mapNotNull null
            if (root.kind != "note" || !history.editable(root) || last.sessionId != first.sessionId ||
                last.id in writable || last.startedAt >= first.startedAt ||
                first.startedAt - last.endedAt >= JournalWork.QUIET_MILLIS) return@mapNotNull null
            refs.code(JournalId.BLOCK,root.id)
        }
    }

    fun binding() = refs.binding()

    fun existingBlock(code: String) = refs.resolve(JournalId.BLOCK,code)

    private fun source(id: String) = refs.code(JournalId.SOURCE,id)

    fun settings(preferences: String) = JSONObject()
        .put("categories",categories.map { it.copy(id=refs.code(JournalId.CATEGORY,it.id)) }.categoryInput())
        .put("preferences",preferences)

    fun prior(block: JournalBlock, last: MemorySegment?, memberships: Map<String,String>) = JSONObject().apply {
        put("id",refs.code(JournalId.BLOCK,block.id))
        put("kind",block.kind)
        if (block.kind == "todo") put("done",block.done)
        put("title",block.title)
        put("body",block.body)
        put("revision",block.revision)
        put("parent_id",block.parent?.let { refs.code(JournalId.BLOCK,it) } ?: JSONObject.NULL)
        val visible = block.pages.sorted().mapNotNull { refs.knownCode(JournalId.PAGE,it) }
        if (visible.isNotEmpty()) put("page_ids",JSONArray(visible))
        val (excluded,active) = memberships.keys.sorted().partition { memberships[it] == "excluded" }
        if (active.isNotEmpty()) put("category_ids",JSONArray(active.map { refs.code(JournalId.CATEGORY,it) }))
        if (excluded.isNotEmpty()) put("excluded_category_ids",JSONArray(excluded.map { refs.code(JournalId.CATEGORY,it) }))
        references[block.id]?.let { put("references",JSONArray(it.map { key -> refs.code(JournalId.BLOCK,key) })) }
        put("source_ids",priorSources(block.id,4))
        val overlap = evidence.getValue(block.id).filter { it in writable }.map(::source)
        if (overlap.isNotEmpty()) put("current_sources",JSONArray(overlap))
        last?.let {
            put("last_at",Instant.ofEpochMilli(it.endedAt).atZone(zone).toOffsetDateTime().toString())
            put("last_session",refs.code(JournalId.SESSION,it.sessionId))
        }
        put("local_time",Instant.ofEpochMilli(block.at).atZone(zone).toOffsetDateTime().toString())
    }

    private fun priorSources(id: String, limit: Int) =
        JSONArray(evidence.getValue(id).takeLast(limit).map(::source))

    fun catalog(selected: List<JournalPage>) = JSONObject()
        .put("page_columns",JSONArray(listOf("id","name","aliases","description")))
        .put("pages",JSONArray(selected.sortedBy { it.id }.map {
            JSONArray().put(refs.code(JournalId.PAGE,it.id)).put(it.name).put(JSONArray(it.aliases.sorted())).put(it.description.take(160))
        }))

    fun transcripts(prior: List<JSONObject>, preceding: List<MemorySegment>, current: List<MemorySegment> = rows): JSONObject {
        val date = Instant.ofEpochMilli(rows.first().startedAt).atZone(zone).toLocalDate()
        val tags = linkedMapOf<AudioTags,Int>()
        fun row(item: MemorySegment, id: String): JSONObject {
            val at = Instant.ofEpochMilli(item.startedAt).atZone(zone)
            val time = if (at.toLocalDate() == date) at.toOffsetDateTime().toOffsetTime().toString()
                else at.toOffsetDateTime().toString()
            return JSONObject().put("id",id).put("text",item.text)
                .put("session",refs.code(JournalId.SESSION,item.sessionId)).put("local_time",time)
                .put("speaker_status",item.speaker.status).put("is_self",item.speakerIsSelf)
                .put("speaker_id",item.speaker.id?.let { refs.code(JournalId.SPEAKER,it) }).put("speaker_name",item.speakerName)
                .put("audio_tag_index",item.audioTags?.let { tags.getOrPut(it) { tags.size } })
        }
        val segments = JSONArray(current.map { row(it,source(it.id)) })
        val held = JSONArray(carried.map { row(it,source(it.id)) })
        val previous = JSONArray(preceding.filter { it.eligibleForAi && it !in carried }.map { row(it,source(it.id)) })
        return JSONObject().put("existing_blocks",JSONArray(prior))
            .apply { if (recentRoots.isNotEmpty()) put("recent_root_ids",JSONArray(recentRoots)) }
            .put("date",date.toString()).put("zone",zone.id)
            .put("audio_tags",JSONArray(tags.keys.map { it.json() }))
            .put("preceding_context",previous).put("segments",segments).put("carried",held)
    }

    fun citedSources(events: JSONArray): Set<String> {
        val codes = rows.associateBy { source(it.id) }
        return buildSet {
            for (i in 0 until events.length()) {
                val topics = events.optJSONObject(i)?.optJSONArray("topics") ?: continue
                for (j in 0 until topics.length()) {
                    val ids = topics.optJSONObject(j)?.optJSONArray("sources") ?: continue
                    for (k in 0 until ids.length()) codes[ids.optString(k)]?.let { add(it.id) }
                }
            }
        }
    }

    fun saveCarry(result: JSONObject, held: Set<String>) {
        result.put("carry",JSONArray(held.map(::source)))
    }

    fun restore(result: JSONObject): JSONObject {
        fun JSONObject.ref(key: String, table: JournalId) {
            val code = optString(key)
            if (code.isNotEmpty()) put(key,this@JournalInput.refs.resolve(table,code))
        }
        fun JSONObject.refs(key: String, table: JournalId) {
            val array = getJSONArray(key)
            for (i in 0 until array.length()) {
                val id = this@JournalInput.refs.resolve(table,array.getString(i))
                require(table != JournalId.SOURCE || id in writable) { "历史原文只读，请引用本批直接证据" }
                array.put(i,id)
            }
        }
        fun JSONObject.each(key: String, visit: JSONObject.() -> Unit) {
            val array = optJSONArray(key) ?: return
            for (i in 0 until array.length()) array.getJSONObject(i).visit()
        }
        return JSONObject(result.toString()).apply {
            if (has("carry")) refs("carry",JournalId.SOURCE)
            each("events") {
                ref("continue_root",JournalId.BLOCK)
                each("topics") {
                    ref("merge_into",JournalId.BLOCK)
                    refs("pages",JournalId.PAGE)
                    if (has("category_ids")) refs("category_ids",JournalId.CATEGORY)
                    refs("sources",JournalId.SOURCE)
                    if (has("commitment_sources")) refs("commitment_sources",JournalId.SOURCE)
                    each("previous") { ref("source",JournalId.SOURCE) }
                    each("entities") {
                        ref("page_id",JournalId.PAGE)
                        refs("sources",JournalId.SOURCE)
                    }
                }
            }
            each("page_descriptions") { ref("id",JournalId.PAGE) }
        }
    }
}
