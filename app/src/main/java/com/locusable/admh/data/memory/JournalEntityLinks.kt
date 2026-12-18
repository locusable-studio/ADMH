package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.session.SessionStore
import java.util.Locale
import java.util.UUID

internal data class EntityLink(val name: String, val description: String)

internal object JournalEntityLinks {
    private fun key(name: String) = name.lowercase(Locale.ROOT)

    private fun catalog(db: SQLiteDatabase): Map<String,JournalPage> = buildMap {
        val pages = JournalStore.pages(db,includeUnlinked=true)
        for (page in pages) for (alias in page.aliases) put(key(alias),page)
        for (page in pages) put(key(page.name),page)
    }

    suspend fun find(context: Context, rawName: String, range: Pair<Long,Long>): EntityMatches {
        val name = requireNotNull(entityName(rawName)) { "请提供具体姓名、昵称或实体名称" }
        return SessionStore.read(context) { db -> findMentions(db,name,catalog(db)[key(name)],range) }
    }

    suspend fun proposeMatches(context: Context, lookup: EntityMatches, selected: List<MentionMatch>,
        description: String): JournalProposal? {
        require(selected.size in 1..50 && selected.distinctBy { it.id }.size == selected.size)
        val blocks = SessionStore.readSnapshot(context) { db ->
            selected.map { match ->
                require(match in lookup.candidates)
                requireNotNull(JournalStore.blocks(db,id=match.id).singleOrNull()?.takeIf { it.revision == match.revision }) {
                    "日记已变化，请重新查找提及"
                }
            }
        }
        return prepare(context,blocks.associateWith { listOf(EntityLink(lookup.name,description)) },"",lookup.copy(candidates=selected))
    }

    private fun verify(db: SQLiteDatabase, block: JournalBlock, links: List<JournalPage>, question: String,
        match: MentionMatch? = null) {
        require(JournalStore.blocks(db,id=block.id).singleOrNull() == block) { "日记已更新，请重新读取" }
        if (match != null) {
            val page = links.single()
            val names = (listOf(page.name) + page.aliases).mapNotNull(::entityName)
            val text = if (match.sourceId == null) listOf(block.title,block.body).joinToString("\n")
            else db.rawQuery("""SELECT m.text FROM block_source s JOIN ambient_memory m ON m.id=s.memory_id
                WHERE s.block_id=? AND s.memory_id=?""",arrayOf(block.id,match.sourceId)).use {
                if (it.moveToFirst()) it.getString(0) else null
            }
            require(text != null && mentionExcerpt(text,names) == match.excerpt) { "提及的上下文已变化，请重新查找" }
            return
        }
        val evidence = listOf(block.title,block.body,question).map(::entityText)
        val sources by lazy { JournalStore.sources(db,block.id).map { entityText(it.text) } }
        for (page in links) {
            val names = (page.aliases + page.name).mapNotNull(::entityName)
            fun supported(text: String) = names.any { mentionsEntity(text,it) }
            require(evidence.any(::supported) || sources.any(::supported)) {
                "名称或已知别名须来自该条日记、关联原文或用户本轮明确给出的名称"
            }
        }
    }

    suspend fun propose(context: Context, assignments: Map<JournalBlock,List<EntityLink>>, question: String) =
        prepare(context,assignments,question,null)

    private suspend fun prepare(context: Context, assignments: Map<JournalBlock,List<EntityLink>>,
        question: String, lookup: EntityMatches?): JournalProposal? {
        require(assignments.size in 1..50)
        val blocks = assignments.keys
        val grouped = assignments.mapValues { (_,items) ->
            require(items.size in 1..20)
            items.map { item -> item.copy(name=requireNotNull(entityName(item.name)) { "请用明确名称，不能用泛称或代词" }) }
        }
        val entities = grouped.values.flatten().distinctBy { key(it.name) }
        val names = entities.map { it.name }
        val keys = names.mapTo(hashSetOf(),::key)
        val known = SessionStore.readSnapshot(context) { db -> catalog(db).filterKeys { it in keys } }
        if (lookup != null) require(known[key(lookup.name)] == lookup.page) { "页面或别名已变化，请重新查找提及" }
        val byName = entities.associate { item ->
            val id = key(item.name)
            id to (known[id] ?: JournalPage(UUID.randomUUID().toString(),item.name,item.description.trim()))
        }
        val resolved = byName.values.distinctBy { it.id }
        val created = resolved.filter { it !in known.values }
        val pending = grouped.mapValues { (block,items) ->
            items.map { byName.getValue(key(it.name)) }.distinctBy { it.id }.filter { it.id !in block.pages }
        }.filterValues { it.isNotEmpty() }
        if (pending.isEmpty()) {
            SessionStore.readSnapshot(context) { db ->
                for (block in blocks) verify(db,block,emptyList(),question)
            }
            return null
        }
        val scope = ChangeScope(linkBlocks=pending.keys.mapTo(mutableSetOf()) { it.id },
            pages=created.mapTo(mutableSetOf()) { it.id })
        fun action(page: JournalPage) = appText(if (page in created) R.string.j_entity_create else R.string.j_entity_link,page.name)
        fun description(page: JournalPage) = page.description.takeIf { page in created && it.isNotBlank() }.orEmpty()
        val title = if (lookup != null) action(resolved.single()) else
            appText(R.string.j_link_entities,pending.values.flatten().distinctBy { it.id }.joinToString("、") { it.name })
        val detail = if (lookup != null) {
            val format = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(java.time.ZoneId.systemDefault())
            listOf(description(resolved.single()),appText(R.string.j_entity_match_count,pending.size),
                pending.keys.joinToString("\n") { format.format(java.time.Instant.ofEpochMilli(it.at)) + "  " + it.title })
                .filter(String::isNotBlank).joinToString("\n")
        } else pending.entries.joinToString("\n\n") { (block,links) ->
            block.title + "\n" + links.joinToString("\n") { page ->
                listOf(action(page),description(page)).filter(String::isNotBlank).joinToString(" · ")
            }
        }
        return JournalHistory.propose(context,title,detail,scope,pending.size > 1,{ db ->
            val current = catalog(db)
            require(names.all { current[key(it)] == known[key(it)] }) { "页面或别名已变化，请重新查询" }
            for ((block,links) in pending) {
                verify(db,block,links,question,lookup?.candidates?.first { it.id == block.id })
                for (page in links) require(!db.rawQuery(
                    "SELECT 1 FROM block_page WHERE block_id=? AND page_id=? AND origin='excluded'",
                    arrayOf(block.id,page.id)).use { it.moveToFirst() }) { "该关联曾被明确移除，请核对人物后用 correct_page_links" }
            }
        }) {
            for (page in created) execSQL("INSERT INTO page(id,name,description,updated_at) VALUES(?,?,?,?)",
                arrayOf<Any>(page.id,page.name,page.description,System.currentTimeMillis()))
            for ((block,links) in pending) {
                for (page in links) execSQL("INSERT INTO block_page(block_id,page_id,origin) VALUES(?,?,'confirmed')",
                    arrayOf(block.id,page.id))
            }
        }
    }
}
