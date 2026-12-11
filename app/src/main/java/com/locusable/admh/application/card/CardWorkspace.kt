package com.locusable.admh.application.card

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.agent.RunState
import com.locusable.admh.tools.ToolCall
import com.locusable.admh.tools.canonicalJson
import com.locusable.admh.application.intake.IntakeMemoryExtractionTool
import com.locusable.admh.application.intake.DraftPreparer
import com.locusable.admh.application.intake.ExtractionInput
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.memory.TopicChanges
import com.locusable.admh.data.session.AgentRun
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.session.ToolResult
import com.locusable.admh.application.conversation.AutomaticWriteScope
import com.locusable.admh.application.conversation.ChatToolPolicy
import com.locusable.admh.data.settings.AgentExecutionPreferences
import com.locusable.admh.domain.card.NoteText
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal class CardWorkspace(private val context: Context) {
    fun setReminder(db: SQLiteDatabase, run: AgentRun, call: ToolCall): ToolResult {
        val loaded = db.rawQuery(
            "SELECT arguments FROM harness_call WHERE run_id = ? AND name = 'skill' AND result IS NOT NULL",
            arrayOf(run.id),
        ).use { cursor ->
            generateSequence { if (cursor.moveToNext()) JSONObject(cursor.getString(0)) else null }
                .any { it.optString("name") == com.locusable.admh.application.time.DateTimeSkill.definition.name }
        }
        require(loaded) { "请先调用 skill 加载 resolve_datetime，再根据原话和发言时间解析提醒时间" }
        val change = JSONObject(call.arguments.toString()).apply {
            remove("key")
            put("operation", "set_reminder")
        }
        val args = JSONObject().put("key", call.arguments.getString("key")).put("changes", JSONArray().put(change))
        return apply(db, run, call, plan(db, run, call.copy(arguments = args), emptyMap())
            .put("reminder_time", change.getString("reminderTime")))
    }

    suspend fun prepare(call: ToolCall, run: AgentRun): Map<Int, JSONObject> {
        if (call.name != "apply_changes") return emptyMap()
        if (com.locusable.admh.data.session.SessionStore.locked(context) { db ->
                applied(db, run, call.arguments.getString("key"), canonicalJson(call.arguments.getJSONArray("changes"))) != null
            }) return emptyMap()
        val changes = call.arguments.getJSONArray("changes")
        require(changes.length() in 1..20)
        val source = checkNotNull(com.locusable.admh.data.CardRepository.get(context, run.sourceId))
        val result = mutableMapOf<Int, JSONObject>()
        for (index in 0 until changes.length()) {
            val change = changes.getJSONObject(index)
            val structured = change.optJSONObject("structured") ?: continue
            require(structured.getString("category") != "note") { "普通笔记直接提供content" }
            var previous: com.locusable.admh.domain.card.CardRecord? = null
            val evidence = com.locusable.admh.data.session.SessionStore.locked(context) { db ->
                val ids = sourceIds(change) + listOfNotNull(change.optString("id").takeIf { it.isNotBlank() })
                val turns = RecordStorage.metadata(context, run.sourceId)?.optJSONArray("conversationTurns")
                val userText = if (turns == null) source.text else (0 until turns.length()).joinToString("\n") { turns.getJSONObject(it).getString("text") }
                userText + "\n" + memorySourceIds(change).joinToString("\n") { id ->
                    val memory = checkNotNull(com.locusable.admh.data.memory.MemoryStore.read(db, id)) { "来源记忆不存在" }
                    requireRead(db, run, "memory:$id", 0, memory.text.length, full = true)
                    memory.text
                } + "\n" + ids.distinct().joinToString("\n") { id ->
                    val record = checkNotNull(RecordStorage.read(context, id)) { "来源笔记不存在" }
                    requireRead(db, run, id, record.revision, record.text.length, full = true)
                    if (id == change.optString("id")) previous = record
                    com.locusable.admh.data.index.ContentVectors.source(record) + "\n" + CardDrafts.editable(record)?.toString().orEmpty()
                }
            }
            result[index] = IntakeMemoryExtractionTool.execute(ExtractionInput(evidence, structured, null) { text, draft, _ ->
                if (draft.getString("category") == "todo") CardDrafts.todo(draft.getJSONObject("data"), text, previous)
                else DraftPreparer.prepare(context, source.copy(text = text), draft).put("suggestedReminderAt", 0)
            })
        }
        return result
    }

    fun read(db: SQLiteDatabase, run: AgentRun, args: JSONObject): ToolResult {
        val id = args.getString("id")
        val record = checkNotNull(RecordStorage.read(context, id)) { "笔记不存在" }
        require(record.intakeComplete && RecordStorage.metadata(context, id)?.optBoolean("conversationOnly") != true) { "这不是已保存笔记" }
        val offset = args.optInt("offset", 0)
        require(offset in 0..record.text.length)
        val limit = args.optInt("limit", 6000)
        require(limit in 1..12_000)
        val end = minOf(record.text.length.toLong(), offset.toLong() + limit).toInt()
        val ranges = readRanges(db, run, id, record.revision)
        ranges.put(JSONArray(listOf(offset, end)))
        db.execSQL("INSERT OR REPLACE INTO harness_read(run_id, note_id, revision, ranges) VALUES (?, ?, ?, ?)",
            arrayOf(run.id, id, record.revision, ranges.toString()))
        val root = checkNotNull(RecordStorage.metadata(context, id))
        val note = checkNotNull(RecordStorage.entry(root, id))
        return ToolResult(JSONObject().put("status", "ok").put("id", id).put("revision", record.revision)
            .put("category", record.category).put("archived", record.archived).put("content", record.text.substring(offset, end))
            .put("offset", offset).put("next_offset", end).put("total_characters", record.text.length).put("has_more", end < record.text.length)
            .put("title", note.optString("title")).put("tags", note.optJSONArray("tags") ?: JSONArray())
            .put("structured", CardDrafts.editable(record) ?: JSONObject.NULL)
            .put("reminder", JSONObject().put("at", record.reminderAt ?: JSONObject.NULL).put("state", record.reminderState)))
    }

    fun plan(db: SQLiteDatabase, run: AgentRun, call: ToolCall, prepared: Map<Int, JSONObject>): JSONObject {
        val args = call.arguments
        val key = args.getString("key")
        require(key.isNotBlank() && key.length <= 120)
        val changes = args.getJSONArray("changes")
        require(changes.length() in 1..20)
        val request = canonicalJson(changes)
        if (applied(db, run, key, request) != null) return JSONObject().put("key", key).put("request", request)
        val roots = linkedMapOf<String, JSONObject>()
        val before = linkedMapOf<String, JSONObject?>()
        val targets = mutableSetOf<String>()
        val noteIds = mutableListOf<String>()
        val deletedIds = mutableListOf<String>()
        for (index in 0 until changes.length()) {
            val change = changes.getJSONObject(index)
            require(change.keys().asSequence().all { it in setOf("operation", "id", "revision", "content", "title", "tags", "edits", "sources", "memory_sources", "structured") ||
                (call.name == "set_reminder" && it == "reminderTime") })
            val operation = change.getString("operation")
            val creating = operation == "create"
            val id = if (creating) "${System.currentTimeMillis()}-${UUID.randomUUID()}" else change.getString("id")
            require(targets.add(id)) { "同一批次不能重复修改同一笔记" }
            val sourceId = RecordStorage.sourceId(id)
            val root = roots.getOrPut(sourceId) {
                if (creating) {
                    before[sourceId] = null
                    JSONObject().put("id", id).put("createdAt", id.substringBefore('-').toLong()).put("durationMillis", 0)
                        .put("schemaVersion", 2).put("revision", 0).put("zoneId", java.time.ZoneId.systemDefault().id)
                        .put("aiState", "ready").put("category", "note").put("archived", false)
                        .put("vectorEligible", true).put("reminderState", "none")
                } else {
                    val value = checkNotNull(RecordStorage.metadata(context, id)) { "目标笔记不存在" }
                    before[sourceId] = JSONObject(value.toString())
                    JSONObject(value.toString())
                }
            }
            val note = checkNotNull(RecordStorage.entry(root, id)) { "目标笔记不存在" }
            val originalNote = JSONObject(note.toString())
            val record = if (creating) null else checkNotNull(RecordStorage.read(context, id))
            if (record != null) {
                require(record.intakeComplete && !root.optBoolean("conversationOnly")) { "目标不是已保存笔记" }
                require(change.getInt("revision") == record.revision) { "笔记版本已变化，请重新read_note" }
                requireRead(db, run, id, record.revision, record.text.length, full = change.has("content") || change.has("structured"))
            } else require(!change.has("id") && !change.has("revision")) { "新建由应用分配ID与版本" }
            for (source in sourceIds(change)) {
                val reference = checkNotNull(RecordStorage.read(context, source)) { "来源笔记不存在" }
                requireRead(db, run, source, reference.revision, reference.text.length, full = true)
            }
            val memorySources = memorySourceIds(change)
            for (memoryId in memorySources) {
                val memory = checkNotNull(com.locusable.admh.data.memory.MemoryStore.read(db, memoryId)) { "来源记忆不存在" }
                requireRead(db, run, "memory:$memoryId", 0, memory.text.length, full = true)
            }
            when (operation) {
                "create", "edit" -> {
                    if (creating) require((change.has("content") || prepared.containsKey(index)) && !change.has("edits")) { "新建须提供content或完整structured" }
                    if (!creating && record!!.category !in setOf("note", "todo") && (change.has("content") || change.has("edits")))
                        require(change.has("structured")) { "修改专用视图内容时必须同时提供完整structured，不能仅改正文" }
                    if (!creating && change.has("structured") && !change.has("content") && !change.has("edits"))
                        require(CardDrafts.editable(record!!)?.let { canonicalJson(it) } == canonicalJson(change.getJSONObject("structured"))) {
                            "修改结构化事实时请同时提供更新后的完整content或edits，保留其他说明，避免正文与字段不一致"
                        }
                    if (change.has("content")) {
                        require(!change.has("edits")) { "局部编辑与全文替换不能同时使用" }
                        val content = change.getString("content")
                        require(content.length <= 100_000)
                        NoteText.validate(content, record?.text.orEmpty())
                        note.put("text", content).put("noteText", content)
                    } else if (change.has("edits")) {
                        require(record != null)
                        val ranges = readRanges(db, run, id, record.revision)
                        var observed = record.text
                        val coverage = MutableList(observed.length) { position -> (0 until ranges.length()).any { rangeIndex ->
                            val range = ranges.getJSONArray(rangeIndex)
                            position >= range.getInt(0) && position < range.getInt(1)
                        } }
                        val edits = change.getJSONArray("edits")
                        for (editIndex in 0 until edits.length()) {
                            val edit = edits.getJSONObject(editIndex)
                            val beforeText = edit.getString("before")
                            val start = observed.indexOf(beforeText)
                            require(start >= 0 && (start until start + beforeText.length).all { coverage[it] }) {
                                "替换片段尚未读取，请先read_note读取对应正文"
                            }
                            observed = NoteText.edit(observed, JSONObject().put("textEdits", JSONArray().put(edit)))
                            coverage.subList(start, start + beforeText.length).clear()
                            coverage.addAll(start, List(edit.getString("after").length) { true })
                        }
                        val content = observed
                        require(content.length <= 100_000)
                        note.put("text", content).put("noteText", content)
                    }
                    prepared[index]?.let { draft ->
                        if (creating && !change.has("content")) {
                            val text = CardDrafts.body(draft)
                            NoteText.validate(text, "")
                            note.put("text", text).put("noteText", text)
                        }
                        draft.keys().forEach { field -> if (field != "text" && field != "noteText") note.put(field, draft.get(field)) }
                    }
                    if (record?.category == "todo" && !change.has("structured") && (change.has("content") || change.has("edits")))
                        note.put("reminderText", com.locusable.admh.domain.card.normalizeReminderTitle(note.getString("text")))
                    if (change.has("title")) { require(change.getString("title").length <= 200); note.put("title", change.getString("title").trim()) }
                    if (change.has("tags")) {
                        val tags = change.getJSONArray("tags")
                        require(tags.length() <= 30)
                        val normalized = (0 until tags.length()).map { tags.getString(it).trim().also { tag -> require(tag.isNotEmpty() && tag.length <= 80) } }.distinct()
                        note.put("tags", JSONArray(normalized))
                    }
                    if (memorySources.isNotEmpty()) {
                        val previous = note.optJSONArray("memorySources") ?: JSONArray()
                        note.put("memorySources", JSONArray(((0 until previous.length()).map { previous.getString(it) } + memorySources).distinct()))
                    }
                    require(creating || canonicalJson(note) != canonicalJson(originalNote)) { "没有实际修改，笔记未写入" }
                    val provenance = sourceIds(change).map { source -> JSONObject().put("id", source)
                        .put("revision", checkNotNull(RecordStorage.read(context, source)).revision) }
                    val history = note.optJSONArray("provenance") ?: JSONArray()
                    history.put(JSONObject().put("run_id", run.id).put("source_id", run.sourceId).put("call_id", call.id)
                        .put("sources", JSONArray(provenance)).put("at", System.currentTimeMillis()))
                    note.put("provenance", history).put("vectorEligible", true)
                }
                "set_reminder" -> {
                    require(call.name == "set_reminder") { "请使用 set_reminder 设置提醒" }
                    val todo = checkNotNull(record)
                    require(todo.category == "todo" && !todo.archived && !todo.todoCompleted) { "请选择未完成的待办" }
                    val at = try {
                        java.time.OffsetDateTime.parse(change.getString("reminderTime")).toInstant().toEpochMilli()
                    } catch (_: java.time.DateTimeException) {
                        error("reminderTime 必须包含日期、时刻和 UTC 偏移")
                    }
                    note.put("reminderAt", at).put("reminderState", "scheduled").put("reminderText", todo.todoTitle)
                }
                "cancel_reminder" -> {
                    requireOnlyOperation(change)
                    com.locusable.admh.domain.card.TodoReminderActions.clear(note)
                }
                "complete" -> {
                    requireOnlyOperation(change)
                    require(record!!.category == "todo") { "只有待办可以标记完成" }
                    note.put("reminderState", "completed").put("reminderAt", 0)
                }
                "delete" -> {
                    requireOnlyOperation(change)
                    note.put("deleted", true)
                    deletedIds.add(id)
                }
                else -> error("未知笔记操作")
            }
            if (record != null) note.put("revision", record.revision + 1)
            if (note !== root) root.put("revision", root.optInt("revision") + 1)
            noteIds.add(id)
        }
        return JSONObject().put("key", key).put("request", canonicalJson(changes)).put("note_ids", JSONArray(noteIds))
            .put("deleted_ids", JSONArray(deletedIds))
            .put("snapshots", JSONArray(roots.map { (id, after) -> JSONObject().put("id", id).put("before", before[id] ?: JSONObject.NULL).put("after", after) }))
    }

    fun changeTopic(db: SQLiteDatabase, run: AgentRun, call: ToolCall): ToolResult {
        val args = call.arguments
        val key = args.getString("key")
        require(key.isNotBlank() && key.length <= 120)
        val request = canonicalJson(JSONObject(args.toString()).put("operation", call.name))
        applied(db, run, key, request)?.let { return it }
        val title = if (call.name == "rename_topic") args.getString("title") else null
        val summary = if (call.name == "update_topic_summary") args.getString("summary") else null
        val targets = args.optJSONArray("topics")?.let { rows ->
            require(call.name == "dissolve_topic" && !args.has("id") && !args.has("revision"))
            require(rows.length() in 1..20)
            List(rows.length(), rows::getJSONObject)
        } ?: listOf(args)
        require(targets.distinctBy { it.getString("id") }.size == targets.size) { "主题不能重复" }
        val snapshots = targets.map { target ->
            val id = target.getString("id")
            val revision = target.getInt("revision")
            val observed = db.rawQuery("""
                SELECT 1 FROM harness_call WHERE run_id=? AND name='read_topic'
                AND json_extract(result,'$.status')='ok' AND json_extract(result,'$.id')=?
                AND json_extract(result,'$.revision')=CAST(? AS INTEGER) LIMIT 1
            """.trimIndent(), arrayOf(run.id, id, revision.toString())).use { it.moveToFirst() }
            require(observed) { "请先用 read_topic 核实目标的当前版本" }
            TopicChanges.plan(db, id, revision, title, summary)
        }
        return apply(db, run, call, JSONObject().put("key", key).put("request", request)
            .put("note_ids", JSONArray()).put("snapshots", JSONArray(snapshots)))
    }

    fun apply(db: SQLiteDatabase, run: AgentRun, call: ToolCall, plan: JSONObject, approved: Boolean = false,
        authorizedAppend: NoteAppend? = null): ToolResult {
        applied(db, run, plan.getString("key"), plan.getString("request"))?.let { return it }
        val snapshots = plan.getJSONArray("snapshots")
        val topicChanges = (0 until snapshots.length()).map(snapshots::getJSONObject).filter { it.optString("kind") == "topic" }
        val deletedIds = plan.optJSONArray("deleted_ids") ?: JSONArray()
        for (index in 0 until snapshots.length()) {
            val after = snapshots.getJSONObject(index).getJSONObject("after")
            require(!after.optBoolean("archived") || after.optBoolean("conversationOnly")) { "归档功能已移除，请重新提出卡片修改" }
            after.optJSONArray("cards")?.let { cards ->
                repeat(cards.length()) { require(!cards.getJSONObject(it).optBoolean("archived")) { "归档功能已移除" } }
            }
        }
        if (topicChanges.isNotEmpty()) {
            check(topicChanges.size == snapshots.length())
            topicChanges.forEach { TopicChanges.verify(db, it) }
        } else verifySnapshots(snapshots)
        val reminderTime = plan.optString("reminder_time").takeIf(String::isNotBlank)
        if (reminderTime != null) {
            require(java.time.OffsetDateTime.parse(reminderTime).toInstant().toEpochMilli() > System.currentTimeMillis()) {
                appText(R.string.approval_reminder_past)
            }
            require(com.locusable.admh.reminders.ReminderManager.notificationsAllowed(context)) {
                appText(R.string.todo_notification_required)
            }
        }
        if (!AgentExecutionPreferences.allowsDangerousOperations(context) && isDangerous(db, run, plan, snapshots, topicChanges))
            return ChatToolPolicy.dangerousOperationDenied()
        if (!approved) {
            if (!AgentExecutionPreferences.isAutomatic(context)) return propose(db, run, call, plan)
            val appendAllowed = authorizedAppend != null && priorRequests(db, run).isEmpty() &&
                appendChange(call)?.let { noteAppend(db, plan, it) } == authorizedAppend
            if (!appendAllowed && !hasAutomaticScope(db, run, call, plan, topicChanges))
                return ChatToolPolicy.unverifiedWriteDenied()
        }
        val records = linkedMapOf<String, JSONObject>()
        val topicResults = if (topicChanges.isNotEmpty()) topicChanges.map { TopicChanges.apply(db, it) } else {
            for (index in 0 until snapshots.length()) {
                val snapshot = snapshots.getJSONObject(index)
                records[snapshot.getString("id")] = snapshot.getJSONObject("after")
            }
            RecordStorage.database(context).saveAll(records)
            emptyList()
        }
        val id = UUID.randomUUID().toString()
        db.execSQL("INSERT INTO harness_change(id, run_id, call_id, snapshots, operation_key, request, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
            arrayOf(id, run.id, call.id, snapshots.toString(), plan.getString("key"), plan.getString("request"), System.currentTimeMillis()))
        plan.optString("undo_id").takeIf { it.isNotBlank() }?.let { db.execSQL("UPDATE harness_change SET undone = 1 WHERE id = ?", arrayOf(it)) }
        records.keys.forEach { RecordStorage.markChanged(context, it) }
        db.execSQL("UPDATE harness_run SET proposal = NULL WHERE id = ?", arrayOf(run.id))
        val source = checkNotNull(RecordStorage.metadata(context, run.sourceId))
        source.remove("operationConfirmation")
        source.put("aiError", if (topicResults.isNotEmpty()) "已保存主题变更，正在继续处理。"
            else "已保存${plan.getJSONArray("note_ids").length()}项笔记变更，正在继续处理。")
        RecordStorage.persist(context, run.sourceId, source)
        RecordStorage.markChanged(context, run.sourceId)
        val notes = plan.getJSONArray("note_ids")
        val revisions = JSONArray()
        for (index in 0 until notes.length()) RecordStorage.read(context, notes.getString(index))?.let { record ->
            revisions.put(JSONObject().put("id", record.id).put("revision", record.revision).put("archived", record.archived))
        }
        for (index in 0 until deletedIds.length()) {
            revisions.put(JSONObject().put("id", deletedIds.getString(index)).put("deleted", true))
        }
        return ToolResult(JSONObject().put("status", "committed").put("change_id", id).put("notes", revisions)
            .apply {
                if (topicResults.size == 1) put("topic", topicResults.single())
                if (topicResults.isNotEmpty()) put("topics", JSONArray(topicResults))
                if (reminderTime != null) put("reminderTime", reminderTime).put("notifications_allowed", true)
            }
            .put("message", "变更已持久化；同一key重试不会重复写入，可通过change_id撤销。"))
    }

    data class NoteAppend(val id: String, val revision: Int, val title: String, val text: String)

    fun automaticAppendCandidate(db: SQLiteDatabase, run: AgentRun, call: ToolCall): NoteAppend? {
        if (!AgentExecutionPreferences.isAutomatic(context)) return null
        val change = appendChange(call) ?: return null
        if (priorRequests(db, run).isNotEmpty()) return null
        return noteAppend(db, plan(db, run, call, emptyMap()), change)
    }

    private fun appendChange(call: ToolCall): JSONObject? {
        if (call.name != "apply_changes") return null
        val rows = call.arguments.getJSONArray("changes")
        if (rows.length() != 1) return null
        val change = rows.getJSONObject(0)
        return change.takeIf {
            it.optString("operation") == "edit" && it.optJSONArray("edits")?.length() == 1 &&
                it.keys().asSequence().all { field -> field in setOf("operation", "id", "revision", "edits", "memory_sources") }
        }
    }

    private fun noteAppend(db: SQLiteDatabase, plan: JSONObject, change: JSONObject): NoteAppend? {
        val snapshot = plan.optJSONArray("snapshots")?.getJSONObject(0) ?: return null
        val id = change.getString("id")
        val before = checkNotNull(RecordStorage.entry(snapshot.getJSONObject("before"), id))
        val title = before.optString("title")
        if (before.optString("category") != "note" || title.isBlank() || title !in noteAliases(db, id)) return null
        val after = checkNotNull(RecordStorage.entry(snapshot.getJSONObject("after"), id))
        val original = checkNotNull(RecordStorage.read(context, id, snapshot.getJSONObject("before"))).text
        val updated = after.getString("text")
        if (!updated.startsWith(original + '\n')) return null
        val text = updated.substring(original.length).trimStart('\n')
        return text.takeIf(String::isNotBlank)?.let { NoteAppend(id, change.getInt("revision"), title, it) }
    }

    private fun hasAutomaticScope(db: SQLiteDatabase, run: AgentRun, call: ToolCall, plan: JSONObject,
        topicChanges: List<JSONObject>): Boolean {
        val scope = AutomaticWriteScope.read(db, run.id)
        if (plan.has("undo_id")) return scope.literal(listOf("撤销变更", "撤销", "undo "), plan.getString("undo_id"))
        if (topicChanges.isNotEmpty()) {
            val names = topicChanges.map { snapshot ->
                val id = snapshot.getString("id")
                val before = snapshot.getJSONObject("before")
                val title = before.getString("title").ifBlank { before.getString("provisional_title") }
                val unique = title.isNotBlank() && db.rawQuery("""
                    SELECT count(*) FROM memory_topic WHERE coalesce(nullif(title,''),provisional_title)=?
                """.trimIndent(), arrayOf(title)).use { it.moveToFirst(); it.getInt(0) == 1 }
                if (unique) setOf(id, title) else setOf(id)
            }
            return when (call.name) {
                "dissolve_topic" -> scope.targets(listOf("解散主题", "dissolve topic "), names)
                "rename_topic" -> scope.targets(listOf("重命名主题", "rename topic "), names, call.arguments.getString("title").trim())
                "update_topic_summary" -> scope.targets(listOf("更新主题摘要", "update topic summary "), names, call.arguments.getString("summary").trim())
                else -> false
            }
        }
        val changes = JSONArray(plan.getString("request"))
        val rows = List(changes.length(), changes::getJSONObject)
        val operation = rows.first().getString("operation")
        if (rows.any { it.getString("operation") != operation }) return false
        if (operation == "create") {
            val change = rows.singleOrNull() ?: return false
            return change.keys().asSequence().all { it in setOf("operation", "content") } &&
                scope.literal(listOf("保存为卡片", "记下", "save as a card"), change.optString("content"), delimited = true) &&
                !priorRequests(db, run).any { request ->
                    request.startsWith('[') && JSONArray(request).let { batch ->
                        (0 until batch.length()).any { batch.getJSONObject(it).optString("operation") == "create" }
                    }
                }
        }
        val names = rows.map { noteAliases(db, it.getString("id")) }
        return when (operation) {
            "delete" -> scope.targets(listOf("删除卡片", "delete card "), names)
            "complete" -> scope.targets(listOf("完成待办", "complete task "), names)
            "cancel_reminder" -> scope.targets(listOf("取消提醒", "cancel reminder for "), names)
            "set_reminder" -> scope.targets(listOf("设置提醒", "set reminder for "), names, plan.getString("reminder_time"))
            "edit" -> {
                val change = rows.singleOrNull() ?: return false
                val field = change.keys().asSequence().filterNot { it in setOf("operation", "id", "revision") }.singleOrNull()
                when (field) {
                    "title" -> scope.targets(listOf("重命名卡片", "rename card "), names, change.getString(field).trim())
                    "content" -> scope.targets(listOf("覆盖卡片", "overwrite card "), names, change.getString(field))
                    else -> false
                }
            }
            else -> false
        }
    }

    private fun noteAliases(db: SQLiteDatabase, id: String): Set<String> {
        val title = RecordStorage.read(context, id)?.title.orEmpty()
        if (title.isBlank()) return setOf(id)
        val ids = db.rawQuery("""
            SELECT id FROM card WHERE coalesce(deleted,0)=0 AND json_extract(details,'$.title')=?
            UNION ALL SELECT r.id FROM recording r WHERE coalesce(r.deleted,0)=0
                AND json_extract(r.details,'$.title')=? AND NOT EXISTS (SELECT 1 FROM card WHERE source_id=r.id)
            LIMIT 2
        """.trimIndent(), arrayOf(title, title)).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
        return if (ids.singleOrNull() == id) setOf(id, title) else setOf(id)
    }

    private fun priorRequests(db: SQLiteDatabase, run: AgentRun): List<String> = db.rawQuery(
        "SELECT request FROM harness_change WHERE run_id=?", arrayOf(run.id),
    ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }

    private fun fullOverwrites(request: String): Int {
        if (!request.startsWith('[')) return 0
        val changes = JSONArray(request)
        return (0 until changes.length()).map(changes::getJSONObject).count {
            it.getString("operation") == "edit" && (it.has("content") || it.has("structured"))
        }
    }

    private fun isDangerous(db: SQLiteDatabase, run: AgentRun, plan: JSONObject, snapshots: JSONArray,
        topicChanges: List<JSONObject>): Boolean {
        if (topicChanges.any { !it.getJSONObject("after").getBoolean("present") }) return true
        if ((plan.optJSONArray("deleted_ids")?.length() ?: 0) > 0) return true
        if (plan.has("undo_id")) {
            var overwritten = 0
            for (index in 0 until snapshots.length()) {
                val snapshot = snapshots.getJSONObject(index)
                if (snapshot.optString("kind") == "topic") continue
                val before = snapshot.getJSONObject("before")
                val after = snapshot.getJSONObject("after")
                if (!before.optBoolean("conversationOnly") && after.optBoolean("conversationOnly")) return true
                val cards = after.optJSONArray("cards") ?: JSONArray().put(after)
                for (cardIndex in 0 until cards.length()) {
                    val card = cards.getJSONObject(cardIndex)
                    val previous = RecordStorage.entry(before, card.getString("id")) ?: continue
                    if (card.optBoolean("deleted")) return true
                    if (previous.optString("text") != card.optString("text") && ++overwritten > 1) return true
                }
            }
        }
        val overwrites = fullOverwrites(plan.getString("request"))
        return overwrites > 1 || overwrites == 1 && priorRequests(db, run).any { fullOverwrites(it) > 0 }
    }

    private fun applied(db: SQLiteDatabase, run: AgentRun, key: String, request: String): ToolResult? =
        db.rawQuery("SELECT id, request, undone FROM harness_change WHERE run_id = ? AND operation_key = ?", arrayOf(run.id, key)).use {
            if (!it.moveToFirst()) return@use null
            require(it.getString(1) == request) { "该key已用于其他变更，请为新操作使用新key" }
            ToolResult(JSONObject().put("status", "already_applied").put("change_id", it.getString(0)).put("undone", it.getInt(2) != 0))
        }

    fun undoPlan(db: SQLiteDatabase, run: AgentRun, changeId: String): JSONObject {
        val snapshots = db.rawQuery("SELECT snapshots, undone FROM harness_change WHERE id = ?", arrayOf(changeId)).use {
            require(it.moveToFirst()) { "变更组不存在" }
            require(it.getInt(1) == 0) { "这组变更已撤销，不会重复撤销" }
            JSONArray(it.getString(0))
        }
        val inverse = JSONArray()
        val notes = mutableListOf<String>()
        for (index in 0 until snapshots.length()) {
            val snapshot = snapshots.getJSONObject(index)
            if (snapshot.optString("kind") == "topic") {
                inverse.put(TopicChanges.undo(db, snapshot))
                continue
            }
            val id = snapshot.getString("id")
            val current = checkNotNull(RecordStorage.metadata(context, id)) { "笔记已删除，不能撤销" }
            require(canonicalJson(current) == canonicalJson(snapshot.getJSONObject("after"))) { "笔记在该变更后已修改，不能覆盖后来的修改；请重新读取" }
            val restored = if (snapshot.isNull("before")) JSONObject(current.toString()).put("conversationOnly", true)
                else JSONObject(snapshot.getJSONObject("before").toString())
            restored.put("revision", current.optInt("revision") + 1)
            restored.optJSONArray("cards")?.let { cards ->
                for (cardIndex in 0 until cards.length()) {
                    val card = cards.getJSONObject(cardIndex)
                    val existing = RecordStorage.entry(current, card.getString("id"))
                    card.put("revision", (existing?.optInt("revision") ?: card.optInt("revision")) + 1)
                }
            }
            inverse.put(JSONObject().put("id", id).put("before", current).put("after", restored))
            notes.add(id)
        }
        return JSONObject().put("key", "undo:$changeId").put("undo_id", changeId).put("request", "undo:$changeId")
            .put("note_ids", JSONArray(notes)).put("snapshots", inverse)
    }

    fun verifySnapshots(snapshots: JSONArray) {
        for (index in 0 until snapshots.length()) {
            val snapshot = snapshots.getJSONObject(index)
            val current = RecordStorage.metadata(context, snapshot.getString("id"))
            val before = if (snapshot.isNull("before")) null else snapshot.getJSONObject("before")
            require(canonicalJson(current) == canonicalJson(before)) { "笔记版本已变化，提案尚未执行；请重新读取并生成变更" }
        }
    }

    private fun propose(db: SQLiteDatabase, run: AgentRun, call: ToolCall, plan: JSONObject): ToolResult {
        val snapshots = plan.getJSONArray("snapshots")
        val notes = plan.getJSONArray("note_ids")
        val roots = (0 until snapshots.length()).associate {
            val snapshot = snapshots.getJSONObject(it)
            snapshot.getString("id") to snapshot
        }
        val changes = if (snapshots.optJSONObject(0)?.optString("kind") == "topic") {
            (0 until snapshots.length()).map { TopicChanges.description(snapshots.getJSONObject(it)) }
        } else (0 until notes.length()).map { index ->
            val id = notes.getString(index)
            val snapshot = roots.getValue(RecordStorage.sourceId(id))
            val before = RecordStorage.entry(snapshot.optJSONObject("before"), id)
            val after = RecordStorage.entry(snapshot.getJSONObject("after"), id)
            val note = checkNotNull(after ?: before)
            val title = note.optString("title").ifBlank { excerpt(note.optString("text")) }
            when {
                plan.has("undo_id") -> appText(R.string.approval_undo_card, title)
                after == null || after.optBoolean("deleted") && before?.optBoolean("deleted") != true -> appText(R.string.approval_delete_card, title)
                before == null -> appText(R.string.approval_create_card, title).let { label ->
                    if (after.optString("title").isBlank()) label
                    else "$label\n${excerpt(after.optString("text"))}".trimEnd()
                }
                plan.has("reminder_time") -> {
                    val at = java.time.Instant.ofEpochMilli(after.getLong("reminderAt")).atZone(java.time.ZoneId.systemDefault())
                    val formatted = java.time.format.DateTimeFormatter.ofLocalizedDateTime(java.time.format.FormatStyle.SHORT)
                        .withLocale(com.locusable.admh.AppLanguage.locale()).format(at)
                    appText(R.string.approval_set_reminder, title, formatted)
                }
                after.optString("reminderState") == "completed" && before.optString("reminderState") != "completed" ->
                    appText(R.string.approval_complete_card, title)
                before.optLong("reminderAt") > 0 && after.optLong("reminderAt") <= 0 ->
                    appText(R.string.approval_cancel_reminder, title)
                else -> buildList {
                    val previousTitle = before.optString("title")
                    add(appText(R.string.approval_update_card, previousTitle.ifBlank { excerpt(before.optString("text")) }))
                    if (previousTitle != after.optString("title")) add(appText(R.string.approval_new_title,
                        after.optString("title").ifBlank { appText(R.string.approval_empty_value) }))
                    val previousText = before.optString("text")
                    val updatedText = after.optString("text")
                    if (previousText != updatedText) {
                        val prefix = previousText.commonPrefixWith(updatedText).length
                        val oldTail = previousText.substring(prefix)
                        val newTail = updatedText.substring(prefix)
                        val suffix = oldTail.commonSuffixWith(newTail).length
                        fun changed(text: String) = excerpt(text.dropLast(suffix)).ifBlank { appText(R.string.approval_empty_value) }
                        add(appText(R.string.approval_text_replacement, changed(oldTail), changed(newTail)))
                    }
                    val tags = after.optJSONArray("tags") ?: JSONArray()
                    if (before.optJSONArray("tags")?.toString() != after.optJSONArray("tags")?.toString()) {
                        add(appText(R.string.approval_new_tags, List(tags.length(), tags::getString).joinToString(", ")
                            .ifBlank { appText(R.string.approval_empty_value) }))
                    }
                }.joinToString("\n")
            }
        }
        return SessionStore.proposeLocked(context, db, run, call, plan, changes)
    }

    private fun excerpt(text: String): String = text.trim().let { if (it.length <= 160) it else "${it.take(160)}…" }

    private fun requireOnlyOperation(change: JSONObject) {
        require(change.keys().asSequence().all { it in setOf("operation", "id", "revision") }) { "该操作只接受operation、id、revision" }
    }

    private fun sourceIds(change: JSONObject): List<String> = change.optJSONArray("sources")?.let { values ->
        require(values.length() <= 50)
        (0 until values.length()).map { values.getString(it) }.distinct()
    }.orEmpty()

    private fun memorySourceIds(change: JSONObject): List<String> = change.optJSONArray("memory_sources")?.let { values ->
        require(values.length() <= 120)
        (0 until values.length()).map { values.getString(it) }.distinct()
    }.orEmpty()

    private fun readRanges(db: SQLiteDatabase, run: AgentRun, id: String, revision: Int): JSONArray = db.rawQuery(
        "SELECT ranges FROM harness_read WHERE run_id = ? AND note_id = ? AND revision = ?", arrayOf(run.id, id, revision.toString())
    ).use { if (it.moveToFirst()) JSONArray(it.getString(0)) else JSONArray() }

    private fun requireRead(db: SQLiteDatabase, run: AgentRun, id: String, revision: Int, length: Int, full: Boolean) {
        val ranges = readRanges(db, run, id, revision)
        require(ranges.length() > 0) { "请先read_note读取目标当前版本，搜索摘要不能替代读取" }
        if (full) {
            var end = 0
            (0 until ranges.length()).map { ranges.getJSONArray(it) }.sortedBy { it.getInt(0) }.forEach { range ->
                if (range.getInt(0) <= end) end = maxOf(end, range.getInt(1))
            }
            require(end >= length) { "尚未读完整篇笔记，请用read_note的offset继续读取" }
        }
    }
}
