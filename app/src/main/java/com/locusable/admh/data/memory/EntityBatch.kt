package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.ContentIndex
import com.locusable.admh.data.memory.JournalStore.ensurePage
import com.locusable.admh.domain.memory.MemorySegment

/** Only used within the transaction that writes the corresponding blocks and their sources. */
internal class EntityBatch(
    private val context: Context, private val db: SQLiteDatabase, rows: List<MemorySegment>,
    private val expected: EntityCatalog?, decisions: List<EntityDecision>, names: Collection<String>,
) {
    private val catalog = JournalStore.entityCatalog(db)
    private val texts = rows.associate { it.id to entityText(it.text) }
    private val choices = decisions.groupBy { entityKey(it.mention) }
    private val declared = (names + decisions.flatMap { listOf(it.name,it.mention) })
        .mapNotNull(::entityName).distinctBy(::entityKey)
    private val proposed = (declared.filter { entityKey(it) !in choices } + decisions.map { it.name })
        .filter { it.isNotEmpty() && catalog.owners(it).isEmpty() }.distinctBy(::entityKey)
    private val created = mutableMapOf<String,String>()
    private val aliases = mutableMapOf<String,String>()

    init {
        check(db.inTransaction())
        if (expected != null) {
            // Organization and review can run concurrently. An unrelated edit need not invalidate this batch.
            val changed = catalog.pages.filter { expected.byId[it.id]?.names != it.names }
            for (name in declared) {
                val before = expected.owners(name).map { it.id }.toSet()
                val after = catalog.owners(name).map { it.id }.toSet()
                check(before == after) { "实体名称归属已变化，请重新核对" }
                if (before.isEmpty() && changed.isNotEmpty()) {
                    check(changed.none { p -> p.names.any { catalog.similar(name,it) } }) { "出现新的近似实体，请重新核对" }
                }
            }
        }
        for (decision in decisions) {
            check(decision.sources.isNotEmpty() && decision.sources.all {
                mentionsEntity(texts.getValue(it),decision.mention)
            })
            if (decision.pageId.isNotEmpty()) check(current(decision.pageId).name == decision.name)
        }
    }

    private fun current(id: String) = catalog.byId.getValue(id).also {
        check(expected == null || expected.byId[id]?.names == it.names) { "引用的实体已变化，请重新核对" }
    }

    fun descriptionUnchanged(id: String) = expected == null ||
        expected.byId[id]?.description == catalog.byId[id]?.description

    fun matching(ids: Set<String>, title: String, body: String, candidates: Set<String>): Set<String> {
        val content = entityText("$title\n$body")
        return candidates.filterTo(mutableSetOf()) { id ->
            val page = catalog.byId[id] ?: return@filterTo false
            page.names.any { it.length > 1 && catalog.grounded(it,content,declared) } &&
                page.names.any { name -> ids.any { catalog.grounded(name,texts.getValue(it),declared) } }
        }
    }

    fun resolve(ids: Set<String>, people: Set<String>, decisions: List<EntityDecision>,
        pages: Set<String>, blockId: String?, excluded: Set<String> = emptySet(),
        newPages: Set<String> = emptySet()): Set<String> {
        val blocked = excluded.toMutableSet()
        if (blockId != null) db.rawQuery("SELECT page_id FROM block_page WHERE block_id=? AND origin='excluded'",
            arrayOf(blockId)).use { c -> while (c.moveToNext()) blocked.add(c.getString(0)) }
        val output = pages.filterTo(mutableSetOf()) { id ->
            val page = current(id)
            val hits = page.names.filter { name -> ids.any { mentionsEntity(texts.getValue(it),name) } }
            hits.isEmpty() || hits.any { name -> ids.any { catalog.grounded(name,texts.getValue(it),declared) } }
        }
        val explicit = decisions.mapTo(hashSetOf()) { entityKey(it.mention) }
        val resolved = decisions.toMutableList()
        val names = newPages + catalog.personMentions(people)
        for (raw in names.mapNotNull(::entityName).distinctBy(::entityKey)) {
            val key = entityKey(raw)
            if (key in explicit) continue
            val sources = ids.filterTo(linkedSetOf()) { catalog.grounded(raw,texts.getValue(it),declared) }
            if (sources.isEmpty()) continue
            val batch = choices[key].orEmpty().mapNotNull { d ->
                val shared = sources.intersect(d.sources)
                if (shared.isEmpty()) null else d.copy(sources=shared,addAlias=false)
            }
            if (batch.isNotEmpty()) {
                resolved.addAll(batch)
                continue
            }
            val owner = catalog.exact(raw)
            if (owner == null && (raw.length < 2 || key in choices || catalog.ambiguous(raw) ||
                    proposed.any { entityKey(it) != key && catalog.similar(raw,it) })) continue
            resolved.add(EntityDecision(raw,owner?.name ?: raw,owner?.id.orEmpty(),sources,false))
        }
        for (d in resolved.filter { it.name.isEmpty() }) output.removeAll(catalog.owners(d.mention).map { it.id }.toSet())
        for (d in resolved.filter { it.name.isNotEmpty() }) {
            check(ids.containsAll(d.sources))
            val raw = entityKey(d.mention)
            val key = entityKey(d.name)
            val owners = catalog.owners(raw)
            if (d.sources.none { catalog.grounded(d.mention,texts.getValue(it),declared) }) continue
            val existing = catalog.owners(d.name)
            if (existing.size > 1 || owners.size > 1) continue
            val owner = existing.singleOrNull()
            if (owners.isNotEmpty() && owners.single().id != owner?.id) continue
            if (owner == null && (key.length < 2 || key in aliases ||
                    (key != raw && choices[key].orEmpty().any { entityKey(it.name) != key }))) continue
            val id = owner?.id ?: created.getOrPut(key) { db.ensurePage(d.name) }
            if (id in blocked) continue
            output.add(id)
            if (d.addAlias && raw != key && raw !in created && raw !in aliases && owners.isEmpty() &&
                choices.getValue(raw).all { entityKey(it.name) == key && it.addAlias } &&
                descriptionUnchanged(id) && safeAlias(d,owner)) {
                val scope = ChangeScope(aliasOwner=id,aliasName=d.mention)
                JournalHistory.record(context,db,scope,appText(R.string.j_add_alias,d.name,d.mention),false) {
                    db.execSQL("INSERT INTO page_alias(page_id,name,created_at) VALUES(?,?,?)",
                        arrayOf<Any>(id,d.mention,System.currentTimeMillis()))
                }
                aliases[raw] = id
            }
        }
        return output - blocked
    }

    private fun safeAlias(d: EntityDecision, owner: JournalPage?): Boolean {
        val raw = d.mention
        if (raw.count(Char::isLetterOrDigit) < 4 || !closeSpelling(raw,d.name) ||
            raw.contains(d.name,true) || d.name.contains(raw,true)) return false
        if (catalog.pages.any { p -> p.id != owner?.id && p.names.any { catalog.similar(raw,it) } }) return false
        val evidence = d.sources.map(texts::getValue)
        val terms = ContentIndex.terms(owner?.description.orEmpty()).filter {
            it.length >= 2 && !raw.contains(it,true) && !d.name.contains(it,true)
        }
        if (evidence.none { text ->
            val hits = terms.filter { mentionsEntity(text,it) }
            if (mentionsEntity(text,d.name)) {
                listOf("又名","也叫","又称","别名是").any { marker ->
                    text.contains(raw + marker + d.name,true) || text.contains(d.name + marker + raw,true)
                }
            } else hits.size >= 2 || hits.any { it.length >= 3 }
        }) return false
        // Respect a user's earlier removal or undo even when a later review proposes the spelling again.
        return !db.rawQuery("SELECT scope FROM journal_change WHERE instr(lower(scope),lower(?))>0",
            arrayOf(raw)).use { c ->
            while (c.moveToNext()) {
                val scope = ChangeScope.decode(c.getString(0))
                if (scope.aliasName.equals(raw,true)) return@use true
            }
            false
        }
    }
}
