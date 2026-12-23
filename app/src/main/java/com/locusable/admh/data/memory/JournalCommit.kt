package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.memory.JournalStore.blocks
import com.locusable.admh.data.memory.JournalStore.inheritPages
import com.locusable.admh.data.memory.JournalStore.pageIdByName
import com.locusable.admh.domain.memory.MemorySegment

/** Queue settlement, fact changes and derived views always commit or roll back together. */
internal object JournalCommit {
    private fun SQLiteDatabase.settlePrefix(rows: List<MemorySegment>, drafts: List<EntryDraft>,
        categories: List<JournalCategory>?, batch: EventBatch?): List<MemorySegment> {
        // A late insertion while the model was running invalidates this prefix.
        val head = rawQuery("SELECT memory_id FROM journal_pending ORDER BY started_at,memory_id LIMIT ?",
            arrayOf(rows.size.toString())).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        check(head == rows.map { it.id }) { "Journal input changed" }
        val used = drafts.flatMapTo(hashSetOf()) { it.sources }
        val carried = batch?.carried.orEmpty()
        for (row in carried) check(MemoryStore.readForAi(this,row.id) == row)
        val material = rows + carried
        if (batch != null) {
            check(used.all { id -> material.any { it.id == id } })
            check(batch.hold.all { id -> rows.any { it.id == id && it.eligibleForAi } })
            check(material.filter { it.id in used }.all { it.eligibleForAi })
            check(batch.hold.none { it in used })
            for (id in used) delete("journal_skipped","memory_id=?",arrayOf(id))
        }
        for (row in rows) if (row.id !in used)
            execSQL("""INSERT OR IGNORE INTO journal_skipped(memory_id) SELECT ?
                WHERE NOT EXISTS (SELECT 1 FROM block_source WHERE memory_id=?)""", arrayOf(row.id,row.id))
        if (categories != null) check(JournalCategories.list(this) == categories)
        for (row in rows) {
            val current = checkNotNull(MemoryStore.read(this, row.id))
            check(current.text == row.text && current.lowInfo == row.lowInfo &&
                current.startedAt == row.startedAt && current.endedAt == row.endedAt)
            if (row.eligibleForAi) check(current.speaker.status == row.speaker.status &&
                current.speaker.id == row.speaker.id && current.speakerIsSelf == row.speakerIsSelf)
            check(delete("journal_pending","memory_id=?",arrayOf(row.id)) == 1)
        }
        return material
    }

    fun apply(context: Context, db: SQLiteDatabase, rows: List<MemorySegment>, drafts: List<EntryDraft>,
        pageDescriptions: Map<String,String>, expected: EntityCatalog?, categories: List<JournalCategory>?,
        batch: EventBatch?) = with(db) {
        check(inTransaction())
        val material = settlePrefix(rows,drafts,categories,batch)
        val sources = material.associateBy { it.id }
        // A delayed transcript can arrive after a daily summary was saved. Only
        // invalidate a current summary whose actual input window changed. Archived
        // snapshots still require the user's explicit regeneration request.
        drafts.flatMap { it.sources }.minOfOrNull { sources.getValue(it).startedAt }
            ?.let { invalidateCurrentSummary(it) }
        for (root in drafts.flatMap { listOfNotNull(it.existingRoot,it.mergeInto) + it.change.links }.distinctBy { it.id }) {
            check(blocks(this, id = root.id).singleOrNull() == root)
        }
        val entities = EntityBatch(context,this,material,expected,drafts.flatMap { it.entities },
            drafts.flatMap { it.newPages + it.people })
        val ids = mutableListOf<String>()
        val touched = mutableMapOf<String,Long>()
        val affected = mutableSetOf<String>()
        val expanded = mutableMapOf<String,JournalBlock>()
        if (batch != null) {
            val targets = drafts.mapNotNull { it.existingEventId }.toSet()
            for (id in targets) batch.families[id]?.let { JournalEvents.checkFamily(this,id,it) }
            JournalEvents.validateContinuity(drafts,sources) { JournalStore.aiSourceEnds(this,it).values.maxOrNull() }
            if (targets.isNotEmpty() || batch.carried.isNotEmpty()) {
                val boundary = JournalEvents.boundary(this,rows.first())
                check(drafts.all { draft ->
                    val target = draft.mergeInto ?: draft.existingRoot
                    target == null || target.id in boundary.resumable
                } && batch.carried.all { it.id in boundary.intervening }) { "Discussion changed during extraction" }
            }
            batch.memberships?.let { expectedLinks ->
                val affectedIds = targets.flatMap { root -> batch.families[root].orEmpty().map { it.id } }.toSet()
                check(JournalCategories.links(this,affectedIds) == expectedLinks.filterKeys { it in affectedIds }) {
                    "Category assignments changed during extraction"
                }
            }
            for (draft in drafts) {
                val target = draft.mergeInto ?: draft.existingRoot ?: continue
                val state = JournalEvents.state(this,target)
                check(target.allowsExtraction(state))
                if (target.parent != null) check(JournalStore.aiSourceIds(this,target.id).isNotEmpty())
                check(!draft.change.replace || state != null)
                if (draft.mergeInto != null && target.parent == null) {
                    check(blocks(this,parent=target.id,limit=1).isEmpty()) { "Cannot merge an aspect into a summary" }
                }
            }
            val roots = drafts.mapNotNull { draft ->
                draft.existingRoot ?: draft.mergeInto?.parent?.let { batch.families[it]?.firstOrNull() }
            }
            for (root in roots.distinctBy { it.id }) {
                val child = JournalEvents.expand(this,root)
                if (child != null) {
                    expanded[root.id] = blocks(this,id=child).single()
                    affected.add(child)
                }
                affected.add(root.id)
            }
        }
        val summaries = linkedMapOf<String,MutableList<EventChange>>()
        val parents = drafts.map { it.parentIndex }.filter { it >= 0 }.toSet()
        for ((index,original) in drafts.withIndex()) {
            val redirected = original.mergeInto?.let { expanded[it.id] }
            val draft = if (redirected != null) original.copy(mergeInto=redirected) else original
            val evidence = draft.sources.map { sources.getValue(it) }
            val at = evidence.minOf { it.startedAt }
            val parent = if (draft.parentIndex < 0) draft.existingRoot?.id else ids[draft.parentIndex]
            val pages = entities.resolve(draft.sources,draft.people,draft.entities,draft.pages,
                draft.mergeInto?.id,newPages=draft.newPages)
            val latest = evidence.maxOf { it.startedAt }
            val target = draft.mergeInto
            if (batch != null && target != null) JournalFacts.preserve(this,target)
            val late = batch != null && target != null && JournalFacts.isEarlier(this,target,latest)
            val historical = late && draft.change.replace
            val entry = if (historical) with(checkNotNull(target)) { draft.copy(title=title,body=body) }
                else draft.forCommit()
            val blockId = JournalStore.put(this, target, at, entry.copy(pages=pages), parent, true)
            if (batch != null) {
                val previous = draft.mergeInto?.let { JournalEvents.state(this,it) }
                val aspect = when {
                    index in parents -> ""
                    previous != null -> previous.name
                    else -> draft.change.aspect
                }
                if (index in parents) JournalEvents.managed(this,blockId,"")
                else JournalEvents.record(this,blockId,draft,latest,aspect)
                (draft.mergeInto?.parent ?: parent)?.let { root ->
                    val changes = summaries.getOrPut(root) { mutableListOf() }
                    val family = batch.families[root]?.firstOrNull()
                    val stale = late || family != null && JournalFacts.isEarlier(this,family,latest)
                    if (!historical) changes.add(if (stale) draft.change.copy(overview="",eventTitle="") else draft.change)
                }
                affected.add(blockId)
                (draft.mergeInto?.parent ?: parent)?.let { affected.add(it) }
            }
            if (!historical) for (page in pages) touched[page] = maxOf(touched[page] ?: Long.MIN_VALUE,latest)
            (draft.existingRoot?.id ?: draft.mergeInto?.parent)?.let { inheritPages(it) }
            ids.add(blockId)
        }
        // A shared parent must not undo a child's explicit exclusion on the original transcript.
        for (index in parents) {
            inheritPages(ids[index])
        }
        if (batch != null) {
            for ((id,changes) in summaries) {
                if (id in expanded || id in batch.families || id in ids && changes.any { it.group != null })
                    JournalEvents.refresh(this,id,changes)
            }
            // Resolve the model's local topic numbers after expansion and parent insertion.
            val topics = buildMap {
                drafts.forEachIndexed { index,draft ->
                    for (number in draft.change.topicNumbers) check(put(number,ids[index]) == null)
                }
            }
            drafts.forEachIndexed { index,draft ->
                val targets = draft.change.links.mapTo(linkedSetOf()) { expanded[it.id]?.id ?: it.id }
                draft.change.linkedTopics.mapTo(targets,topics::getValue)
                if (targets.isNotEmpty()) BlockLinks.record(this,ids[index],targets)
            }
            JournalEvents.finish(this,rows,batch,affected)
        }
        for ((name, description) in pageDescriptions) {
            val text = description.trim()
            if (text.isNotEmpty()) {
                pageIdByName(name)?.let { pageId ->
                    val latest = touched[pageId] ?: return@let
                    if (!entities.descriptionUnchanged(pageId)) return@let
                    execSQL("""UPDATE page SET description=? WHERE record_key=? AND (description='' OR NOT EXISTS
                        (SELECT 1 FROM block_page l JOIN block b ON b.record_key=l.block_id
                         WHERE l.page_id=page.record_key AND l.origin!='excluded' AND b.occurred_at>?))""",
                        arrayOf<Any>(text,pageId,latest))
                }
            }
        }
    }
}
