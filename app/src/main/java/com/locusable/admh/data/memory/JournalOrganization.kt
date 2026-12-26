package com.locusable.admh.data.memory

import android.content.Context
import com.locusable.admh.data.memory.JournalStore.insertPage
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.JournalStore.invalidateSummary
import com.locusable.admh.data.session.SessionStore
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

internal data class EventGroup(val title: String, val body: String, val children: List<String>, val sources: List<String>,
    val pages: Set<String> = emptySet(), val categories: Set<String> = emptySet())

internal fun validateGroups(groups: List<EventGroup>, children: Set<String>, sources: Set<String>) {
    require(groups.size in 1..12)
    fun partition(input: List<String>, expected: Set<String>) = input.size == expected.size && input.toSet() == expected
    require(partition(groups.flatMap { it.children },children)) { "所有直接子记录必须各保留一次" }
    require(partition(groups.flatMap { it.sources },sources)) { "原事件直接关联的每段原文须分配一次" }
    require(groups.all { it.title.isNotBlank() && it.title.length <= 300 && it.body.length <= 4000 })
    require(groups.size == 1 || groups.all { it.children.isNotEmpty() || it.sources.isNotEmpty() }) {
        "拆分的每个事件都须有子记录或原文依据"
    }
}

private fun SQLiteDatabase.rootPageLinks(ids: List<String>): Map<String,Map<String,String>> {
    val links = mutableMapOf<String,MutableMap<String,String>>()
    rawQuery("SELECT block_id,page_id,origin FROM block_page WHERE block_id IN (${ids.joinToString(",") { "?" }})",
        ids.toTypedArray()).use { c ->
        while (c.moveToNext()) links.getOrPut(c.getString(0)) { mutableMapOf() }[c.getString(1)] = c.getString(2)
    }
    return links
}

private fun redistributed(roots: List<String>, links: Map<String,Map<String,String>>, selected: Set<String>): Map<String,String> {
    val byKey = roots.flatMap { links[it].orEmpty().entries }.groupBy({ it.key }, { it.value })
    require(byKey.keys.containsAll(selected)) { "分类或实体必须属于分配到该组的原事件" }
    return buildMap {
        for ((key,origins) in byKey) {
            if ("excluded" in origins) {
                require(key !in selected) { "分配结果与手动移除的关联冲突，请先核对" }
                put(key,"excluded")
            } else if (key in selected) {
                put(key,if ("confirmed" in origins) "confirmed" else "agent")
            }
        }
    }
}

private fun SQLiteDatabase.chatReferences(roots: Set<String>) = buildMap<String,List<String>> {
    rawQuery("SELECT id,links FROM journal_chat WHERE links!=''",null).use { c ->
        while (c.moveToNext()) {
            val ids = c.getString(1).split(',')
            if (ids.any(roots::contains)) put(c.getString(0),ids)
        }
    }
}

internal object JournalOrganization {
    private fun SQLiteDatabase.ensureCurrent(pages: List<JournalPage>) {
        val current = JournalStore.pages(this,true).associateBy { it.id }
        require(pages.all { current[it.id] == it }) { "实体已变化，请重新查询" }
    }

    suspend fun createPage(context: Context, value: String, description: String): JournalProposal {
        val name = requireNotNull(entityName(value)) { "请提供具体的实体名称" }
        require(description.length <= 4000)
        val id = UUID.randomUUID().toString()
        return JournalHistory.propose(context,appText(R.string.j_create_entity,name),description,
            ChangeScope(pages=setOf(id)),false,{ db ->
                require(JournalStore.pages(db,true).none { it.name.equals(name,true) || it.aliases.any { alias -> alias.equals(name,true) } }) {
                    "该名称或别名已经存在"
                }
            }) { insertPage(id,name,description) }
    }

    suspend fun renamePage(context: Context, page: JournalPage, value: String, description: String = page.description): JournalProposal {
        val name = requireNotNull(entityName(value)) { "请提供 1–80 字的具体新名称" }
        val describe = description != page.description
        require(name != page.name || describe) { "实体没有变化" }
        require(!describe || description.length <= 4000)
        val promoted = page.aliases.firstOrNull { it.equals(name,true) }
        val keepOld = !page.name.equals(name,true)
        val scope = ChangeScope(pages=setOf(page.id),renameNames=if (describe) emptySet() else setOf(page.name,promoted ?: name))
        val title = if (name == page.name) appText(R.string.j_edit_entity,page.name) else appText(R.string.j_entity_rename,page.name,name)
        val detail = listOfNotNull(
            if (keepOld) appText(R.string.j_entity_rename_detail,page.name)
            else if (name != page.name) appText(R.string.j_entity_rename_case) else null,
            if (describe) page.description + " → " + description.ifEmpty { appText(R.string.j_clear_text) } else null
        ).joinToString("\n")
        return JournalHistory.propose(context,title,detail,scope,false,{ db ->
            val pages = JournalStore.pages(db,true)
            require(pages.singleOrNull { it.id == page.id } == page) { "实体已变化，请重新查询" }
            require(pages.none { p -> p.id != page.id && (p.name.equals(name,true) || p.aliases.any { it.equals(name,true) }) }) {
                "新名称已被其他实体或别名占用。仅当用户已明确指定两个实体是同一对象及保留方向时，重新核对后用 merge_entities。"
            }
        }) {
            val now = System.currentTimeMillis()
            if (promoted != null) check(delete("page_alias","page_id=? AND name=?",arrayOf(page.id,promoted)) == 1)
            execSQL("UPDATE page SET name=?,description=?,updated_at=? WHERE record_key=?",arrayOf<Any>(name,description,now,page.id))
            if (keepOld) execSQL("INSERT INTO page_alias(page_id,name,created_at) VALUES(?,?,?)",
                arrayOf<Any>(page.id,page.name,now))
        }
    }

    suspend fun updateAlias(context: Context, page: JournalPage, value: String, replacement: String): JournalProposal {
        val old = requireNotNull(page.aliases.singleOrNull { it.equals(value.trim(),true) }) { "该别名不存在" }
        val next = requireNotNull(entityName(replacement))
        require(next != old)
        return JournalHistory.propose(context,appText(R.string.j_edit_entity,page.name),"$old → $next",
            ChangeScope(pages=setOf(page.id)),false,{ db ->
                db.ensureCurrent(listOf(page))
                require(JournalStore.pages(db,true).none { other ->
                    other.name.equals(next,true) || other.aliases.any { it.equals(next,true) && (other.id != page.id || it != old) }
                }) { "名称已被占用" }
            }) {
            execSQL("UPDATE page_alias SET name=? WHERE page_id=? AND name=?",arrayOf(next,page.id,old))
        }
    }

    suspend fun alias(context: Context, page: JournalPage, value: String, remove: Boolean): JournalProposal {
        val alias = if (remove) requireNotNull(page.aliases.singleOrNull { it.equals(value.trim(),true) }) {
            "只能移除该实体已有的别名，不能移除主名称"
        } else requireNotNull(entityName(value)) { "请使用 1–80 字的具体名称或昵称" }
        require(!page.name.equals(alias,true)) { "这个名称已经是实体的主名称" }
        val title = appText(if (remove) R.string.j_remove_alias else R.string.j_add_alias,page.name,alias)
        val detail = appText(if (remove) R.string.j_remove_alias_detail else R.string.j_add_alias_detail)
        return JournalHistory.propose(context,title,detail,ChangeScope(aliasOwner=page.id,aliasName=alias),remove,{ db ->
            db.ensureCurrent(listOf(page))
            if (!remove) {
                val owner = JournalStore.pages(db,true).firstOrNull { p ->
                    p.name.equals(alias,true) || p.aliases.any { it.equals(alias,true) }
                }
                require(owner == null) {
                    if (owner?.id == page.id) "该别名已存在，无需重复添加"
                    else "名称已属于「${owner?.name}」。仅当用户已明确将该实体设为目标实体的别名时，重新核对两者后用 merge_entities。"
                }
            }
        }) {
            if (remove) check(delete("page_alias","page_id=? AND name=?",arrayOf(page.id,alias)) == 1)
            else execSQL("INSERT INTO page_alias(page_id,name,created_at) VALUES(?,?,?)",
                arrayOf<Any>(page.id,alias,System.currentTimeMillis()))
        }
    }

    suspend fun deletePage(context: Context, page: JournalPage): JournalProposal {
        val title = appText(R.string.j_delete_page,page.name)
        val detail = listOfNotNull(
            page.aliases.takeIf { it.isNotEmpty() }?.let { appText(R.string.j_page_aliases,it.joinToString("、")) },
            appText(R.string.j_delete_page_detail,page.count)
        ).joinToString("\n")
        return JournalHistory.propose(context,title,detail,ChangeScope(pages=setOf(page.id)),true,
            { it.ensureCurrent(listOf(page)) }) {
            check(delete("page","record_key=?",arrayOf(page.id)) == 1)
        }
    }

    suspend fun mergePages(context: Context, from: JournalPage, to: JournalPage): JournalProposal {
        require(from.id != to.id)
        val title = appText(R.string.j_merge_pages,from.name,to.name)
        val detail = appText(R.string.j_merge_page_detail,from.count, (from.aliases + from.name).joinToString("、"))
        return JournalHistory.propose(context,title,detail,ChangeScope(pages=setOf(from.id,to.id)),true,
            { db ->
                db.ensureCurrent(listOf(from,to))
                val conflicts = db.rawQuery("""SELECT b.title FROM block_page a
                    JOIN block_page t ON a.block_id=t.block_id JOIN block b ON b.record_key=a.block_id
                    WHERE a.page_id=? AND t.page_id=? AND a.origin IN ('confirmed','excluded')
                    AND t.origin IN ('confirmed','excluded') AND a.origin!=t.origin
                    ORDER BY b.occurred_at DESC LIMIT 5""",arrayOf(from.id,to.id)).use { rows ->
                    buildList { while (rows.moveToNext()) add(rows.getString(0)) }
                }
                require(conflicts.isEmpty()) { "以下日记的手动关联和排除相冲突，先向用户核对归属再合并：" + conflicts.joinToString("、") }
            }) {
            val now = System.currentTimeMillis()
            execSQL("""INSERT INTO block_page(block_id,page_id,origin)
                SELECT block_id,?,origin FROM block_page WHERE page_id=?
                ON CONFLICT(block_id,page_id) DO UPDATE SET origin=excluded.origin
                WHERE excluded.origin IN ('confirmed','excluded') AND block_page.origin NOT IN ('confirmed','excluded')""",arrayOf(to.id,from.id))
            execSQL("UPDATE page_alias SET page_id=? WHERE page_id=?",arrayOf(to.id,from.id))
            delete("page","record_key=?",arrayOf(from.id))
            execSQL("INSERT INTO page_alias(page_id,name,created_at) VALUES(?,?,?)",arrayOf<Any>(to.id,from.name,now))
            val description = listOf(to.description,from.description).filter(String::isNotBlank).distinct().joinToString("\n")
            execSQL("UPDATE page SET description=?,updated_at=? WHERE record_key=?",arrayOf<Any>(description,now,to.id))
        }
    }

    suspend fun correctLink(context: Context, block: JournalBlock, remove: JournalPage?, add: JournalPage?,
        newName: String, description: String): JournalProposal {
        val create = newName.isNotBlank()
        require(remove != null || add != null)
        require(remove?.id != add?.id && (!create || (add == null && remove != null)))
        require(!create || (newName.length <= 80 && newName.none { it == '[' || it == ']' || it.isISOControl() } &&
            description.isNotBlank())) { "同名消歧须提供独立名称与识别依据" }
        val pages = listOfNotNull(remove,add)
        val id = if (create) UUID.randomUUID().toString() else add?.id
        val scope = ChangeScope(setOf(block.id),if (create) setOf(requireNotNull(id)) else emptySet())
        val title = appText(R.string.j_correct_links,remove?.name ?: "—",add?.name ?: newName.ifBlank { "—" })
        val detail = listOf(if (create) description else "",block.title)
            .filter(String::isNotBlank).joinToString("\n")
        return JournalHistory.propose(context,title,detail,scope,false,{ db ->
            db.ensureCurrent(pages)
            if (create) require(JournalStore.pages(db,true).none { p ->
                p.name.equals(newName,true) || p.aliases.any { it.equals(newName,true) }
            }) { "名称已被使用，请明确区分同名人物" }
            require(JournalStore.blocks(db,id=block.id).singleOrNull() == block)
            require(remove == null || remove.id in block.pages)
            require(remove != null || id !in block.pages)
        }) {
            if (create) insertPage(requireNotNull(id),newName,description)
            if (remove != null) execSQL("UPDATE block_page SET origin='excluded' WHERE block_id=? AND page_id=?",
                arrayOf(block.id,remove.id))
            if (id != null) execSQL("""INSERT INTO block_page(block_id,page_id,origin) VALUES(?,?,'confirmed')
                ON CONFLICT(block_id,page_id) DO UPDATE SET origin=excluded.origin""",arrayOf(block.id,id))
            execSQL("UPDATE block SET revision=revision+1 WHERE record_key=?",arrayOf(block.id))
            invalidateSummary(block.at)
        }
    }

    suspend fun organize(context: Context, roots: List<JournalBlock>, groups: List<EventGroup>): JournalProposal {
        require(roots.size in 1..12 && roots.distinctBy { it.id }.size == roots.size &&
            roots.all { it.kind == "note" && it.parent == null }) { "只能整理已读取的顶层笔记事件" }
        val zone = ZoneId.systemDefault()
        require(roots.map { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }.distinct().size == 1) {
            "请分日整理，以保留每天的日记归属"
        }
        val rootIds = roots.map { it.id }
        val (children, sources, visible) = SessionStore.readSnapshot(context) { db ->
            val children = roots.flatMap { JournalStore.blocks(db,parent=it.id,limit=Int.MAX_VALUE) }
            Triple(children,roots.associate { it.id to JournalStore.sourceIds(db,it.id).toSet() },
                roots.flatMap { JournalStore.aiSourceIds(db,it.id) }.toSet())
        }
        val childMap = children.associateBy { it.id }
        val evidence = sources.values.flatten().toSet()
        val plan = if (groups.size == 1 && groups.single().children.isEmpty() && groups.single().sources.isEmpty())
            listOf(groups.single().copy(children=childMap.keys.toList(),sources=visible.toList())) else groups
        validateGroups(plan,childMap.keys,visible)
        val (categoryLinks,pageLinks,chat) = SessionStore.readSnapshot(context) { db ->
            Triple(JournalCategories.links(db,rootIds),db.rootPageLinks(rootIds),
                db.chatReferences(rootIds.toSet()))
        }
        val active = categoryLinks.mapValues { it.value.filterValues { origin -> origin != "excluded" }.keys }
        val allCategories = active.values.flatten().toSet()
        if (plan.size > 1) require(plan.flatMap { it.categories }.toSet() == allCategories) {
            "请读取根记录，按内容完整分配原有 category_ids，不要新增分类"
        }
        val scores = plan.map { group ->
            roots.associate { root ->
                val childrenInGroup = group.children.count { childMap.getValue(it).parent == root.id }
                val shared = group.sources.count { it in sources.getValue(root.id) }
                val score = if (childrenInGroup + shared == 0 && plan.size > 1) 0 else
                    1 + childrenInGroup + shared + (if (group.title == root.title) 20 else 0) +
                        group.categories.count { it in active[root.id].orEmpty() } * 5
                root.id to score
            }
        }
        val contributors = scores.map { row -> row.filterValues { it > 0 }.keys.toList() }
        val targets = rootIds.associateWith { root ->
            plan.indices.filter { root in contributors[it] }.sortedByDescending { scores[it].getValue(root) }
                .also { require(it.isNotEmpty()) { "每个原事件都需要有明确的去向" } }
        }
        val reused = mutableMapOf<Int,JournalBlock>()
        for (root in roots.sortedByDescending { scores[targets.getValue(it.id).first()].getValue(it.id) }) {
            val index = targets.getValue(root.id).firstOrNull { it !in reused } ?: continue
            reused[index] = root
        }
        val ids = plan.indices.map { reused[it]?.id ?: UUID.randomUUID().toString() }
        val retained = (evidence - visible).groupBy { source ->
            val owner = rootIds.first { source in sources.getValue(it) }
            ids.indexOf(owner).takeIf { it >= 0 } ?: targets.getValue(owner).first()
        }
        val localPlan = plan.mapIndexed { index,group ->
            group.copy(sources=group.sources + retained[index].orEmpty())
        }
        val linkedPages = roots.flatMap { it.pages }.toSet()
        val assignments = plan.flatMap { it.pages }.toSet()
        require(assignments.isEmpty() || assignments == linkedPages) { "请完整分配原根记录的 entity_ids，不添加无关实体" }
        if (plan.size > 1 && linkedPages.isNotEmpty() && assignments.isEmpty()) {
            require(children.flatMap { it.pages }.containsAll(linkedPages)) { "请在拆分后的事件中明确分配原有 entity_ids" }
        }
        val categories = plan.mapIndexed { i,g -> redistributed(contributors[i],categoryLinks,
            if (plan.size == 1) allCategories else g.categories) }
        val pages = plan.mapIndexed { i,g ->
            val selected = if (plan.size == 1) linkedPages else if (assignments.isNotEmpty()) g.pages
                else g.children.flatMap { childMap.getValue(it).pages }.filter { it in linkedPages }.toSet()
            redistributed(contributors[i],pageLinks,selected)
        }
        for (root in roots) {
            val destinations = targets.getValue(root.id)
            require(active[root.id].orEmpty().all { key -> destinations.any { categories[it][key] != null && categories[it][key] != "excluded" } }
                && root.pages.all { key -> destinations.any { pages[it][key] != null && pages[it][key] != "excluded" } }) {
                "请按每个原事件的来源分配对应分类和实体"
            }
        }
        val names = SessionStore.read(context) { JournalCategories.list(it).associate { c -> c.id to c.name } }
        val scope = ChangeScope((rootIds + ids + childMap.keys).toSet(),chatIds=chat.keys)
        val title = appText(R.string.j_regroup_events,roots.size,plan.size) + " · " +
            plan.joinToString("、") { it.title }.take(120)
        val detail = roots.joinToString("、") { it.title } + "\n\n" + plan.indices.joinToString("\n\n") { i ->
            val group = plan[i]
            val labels = categories[i].filterValues { it != "excluded" }.keys.mapNotNull(names::get).joinToString(" · ")
            listOf(group.title,labels,group.body,group.children.joinToString("、") { childMap.getValue(it).title })
                .filter(String::isNotBlank).joinToString("\n")
        }
        return JournalHistory.propose(context,title,detail,scope,roots.size > 1 || plan.size > 1,{ db ->
            require(JournalCategories.list(db).filter { it.id in allCategories }.all { it.name == names[it.id] } &&
                JournalCategories.links(db,rootIds) == categoryLinks &&
                db.rootPageLinks(rootIds) == pageLinks && db.chatReferences(rootIds.toSet()) == chat) {
                "关联已变化，请重新读取"
            }
            for (root in roots) {
                require(JournalStore.blocks(db,id=root.id).singleOrNull()==root)
                require(JournalStore.sourceIds(db,root.id).toSet()==sources.getValue(root.id))
                require(JournalStore.aiSourceIds(db,root.id).toSet() == sources.getValue(root.id).intersect(visible))
                require(JournalStore.blocks(db,parent=root.id,limit=Int.MAX_VALUE)==children.filter { it.parent == root.id })
            }
        }) {
            val times = evidence.associateWith { requireNotNull(MemoryStore.read(this,it)).startedAt }
            for (old in roots) {
                delete("block_source","block_id=?",arrayOf(old.id))
                invalidateSummary(old.at)
            }
            for ((index,group) in localPlan.withIndex()) {
                val id = ids[index]
                val old = reused[index]
                val topics = group.children.map(childMap::getValue)
                val at = (topics.map { it.at } + group.sources.map(times::getValue)).minOrNull() ?: roots.minOf { it.at }
                if (old != null) {
                    delete("block_page","block_id=?",arrayOf(id))
                    delete("block_category","block_id=?",arrayOf(id))
                }
                JournalStore.put(this,old,at,EntryDraft(group.title,group.body,sources=group.sources.toSet()),null,true,id)
                if (old == null) execSQL("UPDATE block SET revision=1 WHERE record_key=?",arrayOf(id))
                for ((page,origin) in pages[index]) execSQL("INSERT INTO block_page(block_id,page_id,origin) VALUES(?,?,?)",arrayOf(id,page,origin))
                for ((category,origin) in categories[index]) execSQL("INSERT INTO block_category(block_id,category_id,origin) VALUES(?,?,?)",arrayOf(id,category,origin))
                execSQL("UPDATE block SET occurred_at=? WHERE record_key=?",arrayOf<Any>(at,id))
                for (child in topics) if (child.parent != id)
                    execSQL("UPDATE block SET parent_id=?,revision=revision+1 WHERE record_key=?",arrayOf(id,child.id))
                invalidateSummary(at)
            }
            for ((message,links) in chat) {
                val updated = links.flatMap { old -> targets[old]?.map(ids::get) ?: listOf(old) }.distinct()
                if (updated != links) execSQL("UPDATE journal_chat SET links=? WHERE id=?",arrayOf(updated.joinToString(","),message))
            }
            JournalFacts.redistribute(this,targets,localPlan,ids)
            for (id in rootIds - ids.toSet()) {
                moveBlockReferences(id,ids[targets.getValue(id).first()])
                delete("block","record_key=?",arrayOf(id))
            }
        }
    }
}
