package com.locusable.admh.application.memory

import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.JournalCategory
import com.locusable.admh.data.memory.JournalPage
import com.locusable.admh.domain.memory.AudioTags
import com.locusable.admh.domain.memory.MemorySegment
import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

internal class LocalIds(private val prefix: String) {
    private val residue = "SBPCHXAV".indexOf(prefix.single()).also { require(it >= 0) }
    private val codes = linkedMapOf<String,String>()
    private val ids = mutableMapOf<String,String>()

    fun code(id: String): String = codes.getOrPut(id) {
        // Different residues modulo 11 reject a prefix swap, a single changed digit or an adjacent transposition.
        val hash = id.hashCode()
        var slot = if (codes.size < 8192) (hash xor (hash ushr 16)) and 8191 else codes.size
        var key: String
        do {
            key = prefix + (slot++ * 11 + residue).toString().padStart(5,'0')
        } while (key in ids)
        ids[key] = id
        key
    }

    fun find(id: String) = codes[id]

    fun resolve(code: String): String =
        requireNotNull(ids[code]) { "请逐字复制本次提供的 ${prefix} 编号，包括前导零" }

    fun binding() = JSONArray(codes.map { (id,code) -> JSONArray().put(code).put(id) })
}

internal class JournalInput(
    private val rows: List<MemorySegment>,
    val existing: Map<String,JournalBlock>,
    private val evidence: Map<String,List<String>>,
    pages: List<JournalPage>,
    private val categories: List<JournalCategory>,
    private val zone: ZoneId,
) {
    val blocks = LocalIds("B")
    val pages = LocalIds("P")
    private val types = LocalIds("C")
    private val sources = LocalIds("S")
    private val history = LocalIds("H")
    private val sessions = LocalIds("A")
    private val speakers = LocalIds("V")
    private val context = LocalIds("X")
    private val textById = rows.associate { it.id to it.text.trim() }

    init {
        pages.map { it.id }.sorted().forEach(this.pages::code)
        categories.map { it.id }.sorted().forEach(types::code)
        rows.forEach { sources.code(it.id) }
        existing.values.sortedBy { it.at }.forEach {
            blocks.code(it.id)
            evidence.getValue(it.id).forEach(history::code)
        }
    }

    fun binding() = JSONArray(listOf(blocks,pages,types,sources,history,sessions,speakers,context)
        .map { it.binding() }).toString()

    fun sourceId(code: String) = if (code.startsWith("H")) history.resolve(code) else sources.resolve(code)

    fun settings(preferences: String) = JSONObject()
        .put("categories",categories.map { it.copy(id=types.code(it.id)) }.categoryInput())
        .put("preferences",preferences)

    fun prior(block: JournalBlock, lastAt: Long?, memberships: Map<String,String>) = JSONObject().apply {
        put("id",blocks.code(block.id))
        put("kind",block.kind)
        put("title",block.title)
        put("body",block.body.takeLast(320))
        put("revision",block.revision)
        block.parent?.let { put("parent_id", blocks.code(it)) }
        if (block.pages.isNotEmpty()) put("page_ids",JSONArray(block.pages.sorted().map(pages::code)))
        val (excluded,active) = memberships.keys.sorted().partition { memberships[it] == "excluded" }
        if (active.isNotEmpty()) put("category_ids",JSONArray(active.map(types::code)))
        if (excluded.isNotEmpty()) put("excluded_category_ids",JSONArray(excluded.map(types::code)))
        put("source_ids",priorSources(block.id,4))
        lastAt?.let { put("last_at",Instant.ofEpochMilli(it).atZone(zone).toOffsetDateTime().toString()) }
        put("local_time",Instant.ofEpochMilli(block.at).atZone(zone).toOffsetDateTime().toString())
    }

    fun priorSources(id: String, limit: Int = Int.MAX_VALUE) =
        JSONArray(evidence.getValue(id).takeLast(limit).map(history::code))

    fun catalog(selected: List<JournalPage>) = JSONObject()
        .put("page_columns",JSONArray(listOf("id","name","aliases","description")))
        .put("pages",JSONArray(selected.sortedBy { it.id }.map {
            JSONArray().put(pages.code(it.id)).put(it.name).put(JSONArray(it.aliases.sorted())).put(it.description.take(160))
        }))

    fun transcripts(replies: List<MemorySegment>): JSONObject {
        val date = Instant.ofEpochMilli(rows.first().startedAt).atZone(zone).toLocalDate()
        val tags = linkedMapOf<AudioTags,Int>()
        fun row(item: MemorySegment, id: String): JSONArray {
            val at = Instant.ofEpochMilli(item.startedAt).atZone(zone)
            val time = if (at.toLocalDate() == date) at.toOffsetDateTime().toOffsetTime().toString()
                else at.toOffsetDateTime().toString()
            return JSONArray().put(id).put(sessions.code(item.sessionId)).put(time)
                .put(item.endedAt - item.startedAt).put(item.text)
                .put(item.speaker.status).put(item.speakerIsSelf)
                .put(item.speaker.id?.let(speakers::code) ?: JSONObject.NULL)
                .put(item.speakerName ?: JSONObject.NULL).put(item.speaker.score as Any)
                .put(item.speaker.selfCoverage ?: JSONObject.NULL)
                .put(item.audioTags?.let { tags.getOrPut(it) { tags.size } } ?: JSONObject.NULL)
        }
        val segments = JSONArray(rows.map { row(it,sources.code(it.id)) })
        val repliesJson = JSONArray(replies.map { row(it,context.code(it.id)) })
        return JSONObject().put("date",date.toString()).put("zone",zone.id)
            .put("columns",JSONArray(listOf("id","session","local_time","duration_ms","text","speaker_status",
                "is_self","speaker_id","speaker_name","score","self_coverage","audio_tag_index")))
            .put("audio_tags",JSONArray(tags.keys.map { it.json() }))
            .put("context_replies",repliesJson).put("segments",segments)
    }

    fun source(item: MemorySegment, full: Boolean) = item.json(full).apply {
        put("id",sources.find(item.id) ?: history.find(item.id) ?: context.code(item.id))
        put("session_id",sessions.code(item.sessionId))
        item.speaker.id?.let { getJSONObject("speaker").put("id",speakers.code(it)) }
    }

    fun restore(result: JSONObject): JSONObject {
        fun JSONObject.ref(key: String, table: LocalIds) {
            val code = optString(key)
            if (code.isNotEmpty()) put(key,table.resolve(code))
        }
        fun JSONObject.refs(key: String, table: LocalIds) {
            val array = getJSONArray(key)
            for (i in 0 until array.length()) array.put(i,table.resolve(array.getString(i)))
        }
        fun JSONObject.each(key: String, visit: JSONObject.() -> Unit) {
            val array = optJSONArray(key) ?: return
            for (i in 0 until array.length()) array.getJSONObject(i).visit()
        }
        return JSONObject(result.toString()).apply {
            each("events") {
                ref("continue_root",blocks)
                each("topics") {
                    ref("merge_into",blocks)
                    refs("pages",pages)
                    refs("category_ids",types)
                    val primary = getJSONArray("sources").getString(0)
                    refs("sources",sources)
                    if (rows.size > 1 || optString("source_quote").isNotBlank()) {
                        val text = textById.getValue(getJSONArray("sources").getString(0))
                        val quote = optString("source_quote").trim().ifEmpty { optString("self_commitment").trim() }
                        require(quote.isNotEmpty() && quote.length >= minOf(4,text.length) && text.contains(quote)) {
                            "请核对本议题首条来源 $primary，source_quote 须逐字摘自该行 text，至少 4 字，原文更短时抄全文"
                        }
                    }
                    each("entities") {
                        ref("page_id",pages)
                        refs("sources",sources)
                    }
                }
            }
            each("page_descriptions") { ref("id",pages) }
        }
    }
}
