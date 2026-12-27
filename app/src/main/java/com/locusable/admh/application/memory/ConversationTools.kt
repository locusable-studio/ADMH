package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.ChangeRecord
import com.locusable.admh.data.memory.ChatPlan
import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.JournalFacts
import com.locusable.admh.data.memory.JournalCategories
import com.locusable.admh.data.memory.JournalHistory
import com.locusable.admh.data.memory.JournalId
import com.locusable.admh.data.memory.JournalMessage
import com.locusable.admh.data.memory.JournalStore
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.settings.HighlightVocabulary
import com.locusable.admh.domain.memory.*
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import com.locusable.admh.tools.ToolWork
import java.time.Instant
import java.time.ZonedDateTime
import org.json.JSONArray
import org.json.JSONObject

internal class ConversationTime(val now: ZonedDateTime) {
    fun local(at: Long) = Instant.ofEpochMilli(at).atZone(now.zone).toOffsetDateTime().toString()

    private var selected: Pair<Long,Long>? = null

    fun scopeKey() = selected.toString()
    fun bounds() = selected ?: searchBounds(now)
    fun selectedRange() = selected

    fun selectRange(args: JSONObject): JSONObject {
        val reset = args.optBoolean("all_history")
        require(if (reset) !args.has("date") && !args.has("end_date") else args.optString("date").isNotBlank()) {
            "请指定具体日期，或单独使用 all_history=true 重置"
        }
        selected = if (reset) null else searchBounds(now,args.getString("date"),args.optString("end_date"))
        return describe(bounds()).put("now",now.toString())
    }

    fun describe(bounds: Pair<Long, Long>) = JSONObject().put("from",local(bounds.first))
        .put("until_exclusive",local(bounds.second)).put("zone",now.zone.id)
}

/** Keep each request with its replies, including the original goal of long plans. */
internal class ChatContext private constructor(val current: JournalMessage?, private val history: List<JournalMessage>,
    private val changes: List<ChangeRecord>, private val linkedCodes: Map<String,String>,
    private val superseded: Set<Long>) {
    val linkedEntries = linkedCodes.entries.associate { (id,code) -> code to id }
    fun linkedCode(id: String) = linkedCodes[id]

    companion object {
        private const val MAX_TURNS = 12
        private const val MAX_MESSAGES = 64
        private const val MAX_LINKS = 10

        suspend fun load(context: Context, question: String, activeInputs: List<Long> = emptyList()) = SessionStore.readSnapshot(context) { db ->
            val messages = JournalStore.messages(db,limit=MAX_MESSAGES+1)
            val current = messages.firstOrNull()?.takeIf { it.user && it.text == question }
            val prior = messages.drop(if (current == null) 0 else 1).filterNot { it.id in activeInputs }.take(MAX_MESSAGES)
            val start = prior.asSequence().filter { it.user }.take(MAX_TURNS).lastOrNull()
            val history = if (start != null) prior.takeWhile { it.id >= start.id }
                else if (activeInputs.isEmpty()) prior.take(10) else prior
            val since = history.lastOrNull()?.at
            val changes = if (since == null) emptyList() else JournalHistory.list(db,0).takeWhile { it.at >= since }
            val links = history.filterNot { it.user }.flatMap { it.links.take(MAX_LINKS) }
            ChatContext(current,history,changes,JournalId.BLOCK.codes(db,links),activeInputs.dropLast(1).toSet())
        }
    }

    fun inputs(time: ConversationTime, request: JSONObject, compact: Boolean = false): JSONArray {
        val plans = mutableSetOf<Long>()
        // Preserve both sides of the latest exchange, including the goal of a long-running plan.
        val recent = if (!compact) history else {
            val goal = history.indexOfFirst { it.user }
            when {
                goal < 0 -> history.take(2)
                goal <= 2 -> history.take(goal + 1)
                else -> history.take(2) + history[goal]
            }
        }
        val items = recent.mapIndexed { index, row ->
            val item = row.historyItem(time,if (row.user || index < 10) 1200 else 320)
            if (!row.user && row.links.isNotEmpty()) {
                val links = row.links.take(MAX_LINKS).mapNotNull(linkedCodes::get)
                if (links.isNotEmpty()) item.put("linked_entries",JSONArray(links))
                if (links.size < row.links.size) item.put("links_incomplete",true)
            }
            val plan = row.plan
            if (plan != null && plan.questionId !in superseded && plans.add(plan.questionId) && !plan.successful) {
                val remaining = plan.tasks.mapIndexedNotNull { i, action ->
                    val status = plan.results.getOrNull(i)
                    if (status == ChatPlan.Result.DONE) null else JSONObject()
                        .put("action",action).put("status",status?.name ?: "NOT_COMPLETED")
                }
                item.put("unfinished_tasks",JSONArray(remaining))
            }
            JSONObject().put("role",item.getString("role"))
                .put("content",JSONObject().put("history",item).toString())
        }
        val current = JSONObject(request.toString())
        if (superseded.isNotEmpty()) {
            val done = history.asReversed().mapNotNull { row ->
                val plan = row.plan ?: return@mapNotNull null
                if (plan.questionId !in superseded || plan.review || plan.results.isEmpty()) return@mapNotNull null
                JSONObject().put("task",plan.tasks[plan.results.lastIndex]).put("status",plan.results.last().name)
                    .put("applied_action",row.appliedAction).put("message_id",row.id)
            }
            if (done.isNotEmpty()) current.put("prior_results",JSONArray(done))
        }
        if (recent.size < history.size) current.put("history_compacted",true)
        if (changes.isNotEmpty()) current.put("recent_changes",JSONArray(changes.map {
            JSONObject().put("time",time.local(it.at)).put("label",it.label).put("undone",it.undone)
        }))
        return JSONArray(items.asReversed()).put(JSONObject().put("role","user").put("content",current.toString()))
    }
}

internal fun JournalMessage.historyItem(time: ConversationTime, limit: Int): JSONObject {
    val summary = plan?.aiSummary
    val reply = summary ?: text
    return JSONObject().put("message_id",id).put("time",time.local(at))
        .put("role",if (user) "user" else "assistant").put("text",reply.take(limit))
        .put("applied_action",appliedAction).put("question_id",plan?.questionId)
        .put("truncated",reply.length > limit || text.length > limit).apply {
            if (plan != null && !plan.review && plan.results.isNotEmpty()) {
                put("task",plan.tasks[plan.results.lastIndex])
                put("task_status",plan.results.last().name)
                if (summary != null) put("task_result",text.take(limit))
            }
        }
}

internal fun conversationTools(context: Context, time: ConversationTime, read: MutableMap<String,JournalBlock>,
    details: MutableMap<String, JournalBlock> = mutableMapOf(),
    progress: (String) -> Unit): Map<String,ToolDefinition<JSONObject>> {
    fun number() = JSONObject().put("type","integer").put("minimum",-1000000).put("maximum",1000000)
    fun query() = JsonSchema.string().put("maxLength",300)
    fun offset() = number().put("minimum",0).put("maximum",100000)
    fun requiredId() = JsonSchema.string().put("minLength",1)
    fun readEntry(type: String?) = ToolDefinition.read(JsonSchema.obj("id" to requiredId(),"offset" to offset(), required=listOf("id")),
            "按本轮查到的日记 ID 或 history.linked_entries 读取当前正文、变更历史、原文 ID、所属实体、父子记录、引用和反向引用。offset 同步翻页，历史按发言时间排序。") { args ->
            progress(appText(R.string.j_detail))
            val loaded = mutableMapOf<String,JournalBlock>()
            ToolWork(load = {
                SessionStore.readSnapshot(context) { db ->
                    val block = requireNotNull(JournalStore.blocks(db,id=args.getString("id")).singleOrNull()) { "记录不存在" }
                    val range = time.bounds()
                    require(type == null || block.entryType() == type) { "记录类型不符" }
                    loaded[block.id] = block
                    val start = args.optInt("offset")
                    val children = JournalStore.blocks(db,parent=block.id,ascending=true,limit=11,offset=start)
                    val references = JournalStore.related(db,block.id,false,limit=11,offset=start)
                    val backlinks = JournalStore.related(db,block.id,true,limit=11,offset=start)
                    val history = JournalFacts.history(db,block.id,limit=11,offset=start)
                    val size = maxOf(children.size,references.size,backlinks.size,history.size)
                    fun links(rows: Map<String,String>) = JSONArray(rows.entries.take(10).map {
                        JSONObject().put("id",it.key).put("title",it.value.take(200))
                    })
                    JSONObject().put("id",block.id).put("revision",block.revision).put("title",block.title).put("body",block.body)
                        .put("kind",block.kind).put("done",block.done)
                        .apply {
                            if (history.isNotEmpty() && (start > 0 || history.size > 1 || history.first().second != block.body))
                                put("fact_history", JSONArray(history.take(10).map { (at,content) ->
                                    JSONObject().put("time",time.local(at)).put("content",content)
                                        .put("outside_query_range",at !in range.first until range.second)
                                }))
                        }
                        .put("time",time.local(block.at)).put("parent_id",block.parent)
                        .put("outside_query_range",block.at !in range.first until range.second)
                        .put("source_ids",JSONArray(JournalStore.aiSourceIds(db,block.id)))
                        .put("entity_ids",JSONArray(block.pages))
                        .put("category_ids",JSONArray(JournalCategories.links(db,listOf(block.id))[block.id].orEmpty()
                            .filterValues { it != "excluded" }.keys.sorted()))
                        .put("references",links(references)).put("backlinks",links(backlinks))
                        .put("entities",JSONArray(JournalStore.pages(db).filter { it.id in block.pages }.map { it.name }))
                        .put("children",JSONArray(children.take(10).map {
                            loaded[it.id] = it
                            JSONObject().put("id",it.id).put("title",it.title).put("kind",it.kind)
                                .put("time",time.local(it.at)).put("outside_query_range",it.at !in range.first until range.second)
                                .put("source_ids",JSONArray(JournalStore.aiSourceIds(db,it.id)))
                        })).put("has_more",size>10).put("next_offset",start+minOf(10,size))
                }
            }, commit = { result ->
                read.putAll(loaded)
                val id = result.getString("id")
                details[id] = loaded.getValue(id)
            })
        }
    return mapOf(
        "read_daily_summaries" to ToolDefinition(JsonSchema.obj("offset" to offset(), required = emptyList()),
            "按本地日期倒序读取已有全天总结，每次最多 3 天。没有总结时可另查日记。") { args ->
            val range = time.bounds()
            val start = args.optInt("offset")
            progress(appText(R.string.j_daily_summaries))
            val summaries = SessionStore.read(context) { db ->
                db.rawQuery("""SELECT day_start,content,day_end FROM journal_summary s WHERE day_start>=? AND day_start<?
                    AND NOT EXISTS (SELECT 1 FROM journal_snapshot WHERE day_start=s.day_start)
                    AND NOT EXISTS (SELECT 1 FROM journal_dirty WHERE occurred_at=s.day_start)
                    ORDER BY day_start DESC LIMIT 4 OFFSET ?""",
                    arrayOf(range.first.toString(), range.second.toString(), start.toString())).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add(JSONObject().put("day_start", time.local(cursor.getLong(0)))
                            .put("until_exclusive",time.local(JournalStore.summaryCutoff(
                                MemoryDay(Instant.ofEpochMilli(cursor.getLong(0)).atZone(time.now.zone).toLocalDate(),time.now.zone),
                                cursor.getLong(0),cursor.getLong(2))))
                            .put("content", cursor.getString(1)))
                    }
                }
            }
            JSONObject().put("query_range", time.describe(range)).put("summaries", JSONArray(summaries.take(3)))
                .put("has_more", summaries.size > 3).put("next_offset", start + minOf(3, summaries.size))
        },
        "resolve_search_date_range" to ToolDefinition(JsonSchema.obj(
            "date" to JsonSchema.string().put("description","本地起始日期 YYYY-MM-DD"),
            "end_date" to JsonSchema.string().put("description","本地结束日期 YYYY-MM-DD，包含当天，单日可省略"),
            "all_history" to JSONObject().put("type","boolean"),required=emptyList()),
            "将时间 Skill 给出的具体日期转为当前时区的查询范围，自动用于本项后续检索和翻页。查全部历史用 all_history=true。") { args ->
            progress(appText(R.string.j_time_range))
            time.selectRange(args)
        },
        "resolve_datetime" to ToolDefinition(JsonSchema.obj(
            "source_id" to requiredId(), "message_id" to JSONObject().put("type","integer").put("minimum",1),
            "date" to JsonSchema.string(), "days" to number(), "clock" to JsonSchema.string(),
            "minutes" to number(), required = emptyList()),
            "按发言时间推算日期或时刻。source_id 指原文，message_id 指历史发言，省略则使用当前提问。days 为相对天数，clock 为明确的 24 小时制钟点，minutes 为相对分钟。") { args ->
            progress(appText(R.string.j_time_resolve))
            require(!args.has("source_id") || !args.has("message_id")) { "只能选一个发言来源" }
            val at = when {
                args.has("source_id") -> SessionStore.read(context) { db ->
                    requireNotNull(MemoryStore.readForAi(db,args.getString("source_id"))) { "原文不存在" }.startedAt
                }
                args.has("message_id") -> SessionStore.read(context) { db ->
                    requireNotNull(JournalStore.messages(db,id=args.getLong("message_id")).singleOrNull()) { "发言不存在" }.at
                }
                else -> time.now.toInstant().toEpochMilli()
            }
            val base = Instant.ofEpochMilli(at).atZone(time.now.zone)
            fun optional(name: String) = if (args.has(name)) args.getInt(name) else null
            JSONObject().put("reference",base.toString()).put("resolved",resolveJournalTime(base,
                args.optString("date"),optional("days"),args.optString("clock"),optional("minutes")))
        },
        "memory_overview" to ToolDefinition(JsonSchema.obj(),
            "按时间统计 journal 全部记录、events 顶层事件、sources 有效原文和 all_sources 含低信息的全部原文，返回最新时间。") { args ->
            progress(appText(R.string.j_overview))
            val range = time.bounds()
            SessionStore.readSnapshot(context) { db ->
                fun counts(sql: String) = db.rawQuery(sql,arrayOf(range.first.toString(),range.second.toString())).use {
                    it.moveToFirst()
                    JSONObject().put("count",it.getLong(0)).apply { if (!it.isNull(1)) put("latest",time.local(it.getLong(1))) }
                }
                val (visible,latest) = MemoryStore.visibleStats(db,range,time.now.toInstant().toEpochMilli())
                JSONObject().put("query_range",time.describe(range))
                    .put("journal",counts("SELECT count(*),max(occurred_at) FROM block WHERE occurred_at>=? AND occurred_at<?"))
                    .put("events",counts("SELECT count(*),max(occurred_at) FROM block WHERE parent_id IS NULL AND occurred_at>=? AND occurred_at<?"))
                    .put("all_sources",counts("SELECT count(*),max(started_at) FROM ambient_memory WHERE started_at>=? AND started_at<?"))
                    .put("sources",JSONObject().put("count",visible).put("latest",latest?.let(time::local)))
            }
        },
        "read_journal" to readEntry(null),
        "read_todo" to readEntry("todo"),
        "read_subtopic" to readEntry("subtopic"),
        "search_conversation" to ToolDefinition.read(JsonSchema.obj("query" to query(),"offset" to offset(),
            "message_id" to JSONObject().put("type","integer").put("minimum",1),required=emptyList()),
            "只检索用户与助手之间的聊天记录。仅用于回看消息或消解追问指代，截断处传 message_id。实体创建查 search_entities，日记查 search_journal，录音原话查 search_sources。") { args ->
            progress(searchStep(R.string.j_recall, args.optString("query").takeUnless { args.has("message_id") }))
            val range = time.bounds()
            val start = args.optInt("offset")
            ToolWork(load = {
                val rows = SessionStore.read(context) { db ->
                    JournalStore.messages(db,args.optString("query"),11,id=if (args.has("message_id")) args.getLong("message_id") else null,start=range.first,
                        end=minOf(range.second,time.now.toInstant().toEpochMilli()),offset=start)
                }
                JSONObject().put("query_range",time.describe(range)).put("messages",JSONArray(rows.take(10).map {
                    it.historyItem(time,if (args.has("message_id")) Int.MAX_VALUE else 1500)
                })).put("has_more",rows.size>10).put("next_offset",start+minOf(10,rows.size))
            })
        },
        "search_highlight_words" to ToolDefinition(JsonSchema.obj("query" to query(),"offset" to offset(),required=emptyList()),
            "按名称查询高亮词汇和颜色。实体名称用 search_entities 查询。") { args ->
            progress(searchStep(R.string.highlight_vocabulary_search, args.optString("query")))
            val start = args.optInt("offset")
            val marked = HighlightVocabulary.load(context)
            val words = marked.keys.filter { it.contains(args.optString("query"),true) }.sorted().drop(start)
            JSONObject().put("words",JSONArray(words.take(30).map {
                JSONObject().put("word",it).put("color",marked[it])
            })).put("has_more",words.size>30).put("next_offset",start+minOf(30,words.size))
        },
    )
}
