package com.locusable.admh.data.memory

import android.content.Context
import com.locusable.admh.data.memory.JournalStore.insertPage
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.session.SessionStore
import java.util.Locale
import java.util.UUID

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

    suspend fun proposeMatch(context: Context, lookup: EntityMatches, match: MentionMatch,
        description: String): JournalProposal? {
        require(match in lookup.candidates)
        val block = SessionStore.readSnapshot(context) { db ->
            requireNotNull(JournalStore.blocks(db,id=match.id).singleOrNull()?.takeIf { it.revision == match.revision }) {
                "日记已变化，请重新查找提及"
            }
        }
        return prepare(context,block,lookup.name,description,lookup.page,"",match)
    }

    suspend fun propose(context: Context, block: JournalBlock, rawName: String, description: String, question: String): JournalProposal? {
        val name = requireNotNull(entityName(rawName)) { "请用明确名称，不能用泛称或代词" }
        val known = SessionStore.readSnapshot(context) { db -> catalog(db)[key(name)] }
        return prepare(context,block,name,description,known,question,null)
    }

    private fun verify(db: SQLiteDatabase, block: JournalBlock, page: JournalPage, question: String,
        match: MentionMatch? = null) {
        require(JournalStore.blocks(db,id=block.id).singleOrNull() == block) { "日记已更新，请重新读取" }
        val names = (listOf(page.name) + page.aliases).mapNotNull(::entityName)
        if (match != null) {
            val text = if (match.sourceId == null) listOf(block.title,block.body).joinToString("\n")
            else db.rawQuery("""SELECT m.text FROM block_source s JOIN ambient_memory m ON m.record_key=s.memory_id
                WHERE s.block_id=? AND s.memory_id=?""",arrayOf(block.id,match.sourceId)).use {
                if (it.moveToFirst()) it.getString(0) else null
            }
            require(text != null && mentionExcerpt(text,names) == match.excerpt) { "提及的上下文已变化，请重新查找" }
            return
        }
        val evidence = listOf(block.title,block.body,question).map(::entityText)
        val sources by lazy { JournalStore.sources(db,block.id).map { entityText(it.text) } }
        fun supported(text: String) = names.any { mentionsEntity(text,it) }
        require(evidence.any(::supported) || sources.any(::supported)) {
            "名称或已知别名须来自该条日记、关联原文或用户本轮明确给出的名称"
        }
    }

    private suspend fun prepare(context: Context, block: JournalBlock, name: String, description: String,
        known: JournalPage?, question: String, match: MentionMatch?): JournalProposal? {
        if (known != null && known.id in block.pages) {
            SessionStore.readSnapshot(context) { db ->
                require(JournalStore.blocks(db,id=block.id).singleOrNull() == block) { "日记已更新，请重新读取" }
            }
            return null
        }
        val page = known ?: JournalPage(UUID.randomUUID().toString(),name,description.trim())
        val scope = ChangeScope(linkBlocks=setOf(block.id),pages=if (known == null) setOf(page.id) else emptySet())
        val title = appText(if (known == null) R.string.j_entity_create else R.string.j_entity_link,page.name)
        val format = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(java.time.ZoneId.systemDefault())
        val detail = listOfNotNull(page.description.takeIf { known == null && it.isNotBlank() },
            format.format(java.time.Instant.ofEpochMilli(block.at)) + "  " + block.title).joinToString("\n")
        return JournalHistory.propose(context,title,detail,scope,false,{ db ->
            require(catalog(db)[key(name)] == known) { "实体或别名已变化，请重新查询" }
            verify(db,block,page,question,match)
            require(!db.rawQuery("SELECT 1 FROM block_page WHERE block_id=? AND page_id=? AND origin='excluded'",
                arrayOf(block.id,page.id)).use { it.moveToFirst() }) { "该关联曾被明确移除，请核对人物后用 correct_entity_links" }
        }) {
            if (known == null) insertPage(page.id,page.name,page.description)
            execSQL("INSERT INTO block_page(block_id,page_id,origin) VALUES(?,?,'confirmed')",arrayOf(block.id,page.id))
        }
    }
}
