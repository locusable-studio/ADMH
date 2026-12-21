package com.locusable.admh.data.memory

import android.database.sqlite.SQLiteDatabase

internal data class MentionMatch(
    val id: String, val at: Long, val parent: String?, val title: String, val revision: Int,
    val excerpt: String, val sourceId: String?,
)

internal data class EntityMatches(
    val name: String, val page: JournalPage?, val candidates: List<MentionMatch>,
    val linked: Int, val excluded: Int,
)

internal fun findMentions(db: SQLiteDatabase, name: String, page: JournalPage?, range: Pair<Long,Long>): EntityMatches {
    val names = (listOf(page?.name ?: name) + page?.aliases.orEmpty()).mapNotNull(::entityName).distinct()
    require(names.isNotEmpty())
    val matches = mutableMapOf<String,MentionMatch>()
    val linked = mutableSetOf<String>()
    val excluded = mutableSetOf<String>()
    val needles = names.map { it.replace(" ","") }.distinct()
    fun collect(from: String, text: String, source: String) {
        val match = needles.joinToString(" OR ") { "instr(lower(replace(replace($text,' ',''),'　','')),lower(?))>0" }
        val sql = """SELECT b.record_key,b.occurred_at,b.parent_id,b.title,b.revision,l.origin,$text,$source
            FROM $from LEFT JOIN block_page l ON l.block_id=b.record_key AND l.page_id=?
            WHERE b.occurred_at>=? AND b.occurred_at<? AND ($match)"""
        val args = listOf(page?.id.orEmpty(),range.first.toString(),range.second.toString()) + needles
        db.rawQuery(sql,args.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                if (id in linked || id in excluded || matches[id]?.sourceId != null) continue
                if (!c.isNull(7) && com.locusable.admh.domain.text.isLowInformationTranscript(c.getString(6))) continue
                val excerpt = mentionExcerpt(c.getString(6),names) ?: continue
                when (c.getString(5)) {
                    "excluded" -> excluded.add(id)
                    null -> matches[id] = MentionMatch(id,c.getLong(1),c.getString(2),c.getString(3),c.getInt(4),excerpt,c.getString(7))
                    else -> linked.add(id)
                }
            }
        }
    }
    collect("block b","(b.title||char(10)||b.body)","NULL")
    collect("ambient_memory m JOIN block_source s ON s.memory_id=m.record_key AND m.low_info=0 JOIN block b ON b.record_key=s.block_id","m.text","m.record_key")
    return EntityMatches(name,page,matches.values.sortedWith(compareByDescending<MentionMatch> { it.at }.thenBy { it.id }),
        linked.size,excluded.size)
}
