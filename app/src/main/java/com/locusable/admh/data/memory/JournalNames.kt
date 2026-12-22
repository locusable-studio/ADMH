package com.locusable.admh.data.memory

import android.database.sqlite.SQLiteDatabase

private val wikiName = Regex("""\[\[([^\[\]\n]+)]]""")

internal fun String.plainJournalText() = replace(wikiName, "$1")

private data class Mention(val start: Int, val end: Int, val page: JournalPage)

internal fun String.journalText(
    pages: List<JournalPage>, onLink: ((String, Int, Int) -> Unit)? = null,
): String {
    val source = plainJournalText()
    if (pages.isEmpty() || source.isEmpty()) return source
    val hits = buildList {
        for (page in pages) for (name in listOf(page.name) + page.aliases) {
            var start = entityPosition(source, name)
            while (start >= 0) {
                add(Mention(start, start + name.length, page))
                start = entityPosition(source, name, start + name.length)
            }
        }
    }.sortedWith(compareBy({ it.start }, { -it.end }))
    if (hits.isEmpty()) return source
    return buildString {
        var end = 0
        for (hit in hits) {
            if (hit.start < end) continue
            append(source, end, hit.start)
            val start = length
            append(hit.page.name)
            onLink?.invoke(hit.page.id, start, length)
            end = hit.end
        }
        append(source, end, source.length)
    }
}

internal fun SQLiteDatabase.namesForBlocks(ids: Collection<String>): Map<String, List<JournalPage>> = buildMap {
    for (batch in ids.distinct().chunked(500)) {
        val marks = batch.joinToString(",") { "?" }
        rawQuery("""
            SELECT l.block_id,p.record_key,p.name,a.name FROM block_page l
            JOIN page p ON p.record_key=l.page_id LEFT JOIN page_alias a ON a.page_id=p.record_key
            WHERE l.block_id IN ($marks) AND l.origin!='excluded'
            ORDER BY l.block_id,p.record_key,a.created_at,a.name
        """, batch.toTypedArray()).use { rows ->
            val blocks = mutableMapOf<String, MutableList<JournalPage>>()
            var aliases = mutableListOf<String>()
            while (rows.moveToNext()) {
                val block = rows.getString(0)
                val id = rows.getString(1)
                val linked = blocks.getOrPut(block) { mutableListOf() }
                if (linked.lastOrNull()?.id != id) {
                    aliases = mutableListOf()
                    linked.add(JournalPage(id, rows.getString(2), "", aliases = aliases))
                }
                if (!rows.isNull(3)) aliases.add(rows.getString(3))
            }
            putAll(blocks)
        }
    }
}
