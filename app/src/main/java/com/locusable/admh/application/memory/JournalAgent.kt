package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.R
import com.locusable.admh.prompts.AppPrompts
import com.locusable.admh.appText
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.application.agent.StructuredResultTool
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.tools.JsonSchema
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object JournalAgent {
    suspend fun organize(context: Context, cutoff: Long, config: AiConfig, checkConfig: suspend () -> Unit,
        request: suspend (AiConfig,AiProfile,JSONObject) -> String = ResponsesClient::request) =
        JournalExtraction.organize(context,cutoff,config,checkConfig,request)

    fun parse(json: JSONObject, rows: List<MemorySegment>, pages: List<JournalPage>,
        existing: Map<String,JournalBlock> = emptyMap(), categories: List<JournalCategory> = emptyList(),
        memberships: Map<String,Map<String,String>> = emptyMap()) =
        JournalSubmission.parse(json,rows,pages,existing,categories,memberships)

    fun parsePageDescriptions(json: JSONObject, sources: List<MemorySegment>, drafts: List<EntryDraft>,
        pages: List<JournalPage>) = JournalSubmission.parsePageDescriptions(json,sources,drafts,pages)

    suspend fun finishDueDays(context: Context, checkConfig: suspend () -> Unit, now: ZonedDateTime,
        generate: (suspend (Context, List<JournalBlock>) -> String)? = null) =
        DailyJournal.finishDueDays(context,checkConfig,now,generate)

    suspend fun finishDay(context: Context, checkConfig: suspend () -> Unit, now: ZonedDateTime = ZonedDateTime.now(),
        generate: (suspend (Context, List<JournalBlock>) -> String)? = null) =
        DailyJournal.finishDay(context,checkConfig,now,generate)

    fun summaryTool(minBodyParagraphs: Int = 0) = DailyJournal.summaryTool(minBodyParagraphs)

    suspend fun writeSummary(day: MemoryDay, blocks: List<JournalBlock>,
        write: suspend (JSONArray, StructuredResultTool<String>) -> String) = DailyJournal.writeSummary(day,blocks,write)

    data class Answer(val text: String, val links: List<String>, val proposal: String,
        val target: JournalBlock?, val choices: List<String>, val changes: List<JournalChange>,
        val confirmation: JournalProposal? = null, val autoApplyAllowed: Boolean = false, val deletion: Boolean = false) {
        val newNote get() = target == null && proposal.isNotBlank() && confirmation == null && changes.isEmpty()
    }

    internal fun parseChanges(edits: JSONArray, read: Map<String,JournalBlock>): List<JournalChange> =
        List(edits.length(), edits::getJSONObject).groupBy { it.getString("id") }.map { (id, group) ->
            val original = requireNotNull(read[id]) { "请先读取要修改的日记" }
            if (group.all { it.getString("action") == "replace" }) {
                JournalChange.replace(original,group.map { edit ->
                    require(edit.optString("title").isEmpty()) { "局部替换不要提交整条标题" }
                    JournalReplacement(edit.getString("field"),edit.getString("before"),
                        edit.getString("after"),edit.optBoolean("all"))
                })
            } else {
                require(group.size == 1) { "同一条记录不能同时替换、重命名或删除" }
                val edit = group.single()
                require(listOf("field","before","after","all").none(edit::has)) { "局部替换请用 replace" }
                val title = edit.optString("title").trim()
                val delete = edit.getString("action") == "delete"
                require(if (delete) title.isEmpty() else edit.getString("action") == "rename" && title.length in 1..4000)
                JournalChange(original,if (delete) null else title)
            }
        }

    // With automation off, only an explicitly requested new note can skip manual confirmation.
    internal suspend fun checkNewNote(config: AiConfig, turn: JournalTurn, text: String,
        request: suspend (AiConfig, AiProfile, JSONObject) -> String): Boolean {
        require(!turn.autoApplyAtSend)
        val data = JSONObject().put("question", turn.question).put("task_number", turn.index + 1)
            .put("current", turn.current).put("clarification", turn.clarification).put("text", text)
        val check = StructuredResultTool("new_note_intent", "判断用户是否明确要求新增笔记。",
            AppPrompts.Journal.newNoteIntent, JsonSchema.obj(
                "task_number" to JSONObject().put("type", "integer"),
                "decision" to JsonSchema.string("explicit", "unclear", "not_requested"),
            )) { result ->
            require(result.getInt("task_number") == data.getInt("task_number"))
            result.getString("decision")
        }
        val decision = try {
            withTimeoutOrNull(15_000) {
                runTaskAgent(config, journalInput(data), check, request = request, maxRequests = 1)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        require(decision != "not_requested") { "当前请求未要求新增笔记，请按原话回答，留空 proposal。" }
        return decision == "explicit"
    }

    internal suspend fun allowRecordingPlace(config: AiConfig, scope: JSONObject,
        request: suspend (AiConfig,AiProfile,JSONObject) -> String): Boolean {
        val intent = StructuredResultTool("recording_place_intent","判断用户是否明确要求按录音所在地查询。",
            AppPrompts.Journal.recordingPlaceIntent,JsonSchema.obj("explicit" to JSONObject().put("type","boolean"))) {
            it.getBoolean("explicit")
        }
        return try {
            withTimeoutOrNull(15_000) {
                runTaskAgent(config,journalInput(scope),intent,request=request,maxRequests=1)
            } ?: throw IllegalArgumentException("录音位置查询意图核对超时")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw IllegalArgumentException("无法核对录音位置查询范围，未读取位置数据")
        }
    }

    suspend fun ask(context: Context, question: String, config: AiConfig,
        preview: (String) -> Unit = {},
        turn: JournalTurn = JournalTurn(question),
        request: suspend (AiConfig,AiProfile,JSONObject) -> String = { settings, profile, body ->
            val stream = if (body.optString("_usage_purpose") == "background:answer_journal") {
                preview("")
                JournalAnswerStream(preview)
            } else null
            ResponsesClient.requestToolStream(settings, profile, body) { name, delta ->
                if (name == "answer_journal") stream?.append(delta)
            }
        },
        progress: (String) -> Unit): Answer = withContext(Dispatchers.IO) {
        require(question == turn.question && !turn.finished)
        val read = mutableMapOf<String,JournalBlock>()
        val knownPages = mutableMapOf<String,JournalPage>()
        val details = mutableMapOf<String, JournalBlock>()
        val policy = JournalWritePolicy(turn,read,details) { row ->
            JournalStore.hasUniqueTitle(RecordingDatabase.get(context).readableDatabase, row)
        }
        val schema = JsonSchema.obj("answer" to JsonSchema.string(),"links" to journalStrings(),"proposal" to JsonSchema.string(),
            "task_number" to JSONObject().put("type","integer").put("description","有任务清单时填当前 in_progress 项的 number"),
            "confirmation_id" to JsonSchema.string().put("description","当前任务准备好的修改方案编号"),
            "edit_id" to JsonSchema.string(),"choices" to journalStrings(),
            "changes" to JsonSchema.array(JsonSchema.obj("id" to JsonSchema.string(),
                "action" to JsonSchema.string("delete","rename","replace"),"title" to JsonSchema.string(),
                "field" to JsonSchema.string("title","body"),
                "before" to JsonSchema.string().put("minLength",1).put("maxLength",4000),
                "after" to JsonSchema.string().put("maxLength",4000),
                "all" to JSONObject().put("type","boolean"),required=listOf("id","action"))),
            required=listOf("answer","links","proposal"))
        val actions = JournalChangeTools(context,question,read,knownPages,{ turn.current },{ turn.clarification },progress)
        val tool = JournalSkills.result("answer_journal","提交当前任务的回答和相关记录。由应用执行并继续下一项，不向用户索要确认。",AppPrompts.Journal.answer,schema) { result ->
            val it = turn.sources.restore(result)
            turn.validateAnswer(it)
            val links = it.getJSONArray("links").journalIds()
            require(read.keys.containsAll(links) && it.getString("answer").isNotBlank())
            val target = it.optString("edit_id").takeIf(String::isNotBlank)?.let { id -> requireNotNull(read[id]) }
            val proposal = it.getString("proposal").trim()
            val choices = it.optJSONArray("choices")?.journalIds().orEmpty().filter { choice -> choice.length in 1..100 }.take(4)
            require(proposal.length<=4000 && (target==null || proposal.isNotEmpty()))
            require(choices.isEmpty() || proposal.isEmpty())
            val edits=it.optJSONArray("changes") ?: JSONArray()
            require(edits.length()==0 || (proposal.isEmpty() && choices.isEmpty()))
            val changes = parseChanges(edits,read)
            val id = it.optString("confirmation_id")
            require(id.isBlank() || (changes.isEmpty() && choices.isEmpty() && proposal.isEmpty() && target == null))
            val confirmation = actions.select(id,clarifying=choices.isNotEmpty())
            val answer = Answer(it.getString("answer"),links.toList(),proposal,target,choices,changes,confirmation)
            if (!turn.autoApplyAtSend && answer.newNote) {
                answer.copy(autoApplyAllowed = checkNewNote(config, turn, proposal, request))
            } else policy.validate(id, answer)
        }
        val recent = turn.history ?: SessionStore.read(context) { JournalStore.messages(it,limit=11) }.also { turn.history = it }
        val current = recent.firstOrNull()?.takeIf { it.user && it.text == question }
        val history = recent.drop(if (current == null) 0 else 1).take(10)
        val now = turn.now ?: (current?.let { java.time.Instant.ofEpochMilli(it.at).atZone(java.time.ZoneId.systemDefault()) }
            ?: ZonedDateTime.now()).also { turn.now = it }
        val time = ConversationTime(now)
        val conversation = history.asReversed().chunked(2).map { pair ->
            JSONObject().put("history", JSONArray(pair.map {
                JSONObject().put("role", if (it.user) "user" else "assistant").put("text", it.text.take(1200))
                    .put("truncated",it.text.length > 1200).put("message_id",it.id).put("time",time.local(it.at))
            }))
        } + JSONObject().put("question", question).put("auto_apply", turn.autoApplyAtSend).put("now", now.toString()).put("weekday",now.dayOfWeek.name).put("task_list", turn.state())
        val handlers = journalTools(context,time,read,details,knownPages,actions,{ turn.current },{ turn.clarification },
            authorizePlace = { scope -> allowRecordingPlace(config,scope.put("question",question),request) }, progress=progress)
        val catalog = JournalToolCatalog(policy.guard(handlers)) { progress(appText(it)) }
        fun taskStarted(count: Int) {
            if (count > 1) progress(turn.action.ifBlank { appText(R.string.j_task_progress, turn.index + 1, count) })
        }
        if (turn.planned) taskStarted(turn.size)
        val planner = turn.planner { count ->
            actions.discardPlans()
            taskStarted(count)
        }
        runTaskAgent(config,journalInput(*conversation.toTypedArray()),tool,request=request,maxRequests=16,
            scope={ "${turn.planned}:${turn.size}:${time.scopeKey()}:${JournalStore.changes.value}:${MemoryStore.changes.value}" },
            onCompact={ call ->
                if (call.name == "read_journal") details.remove(turn.sources.restore(call.arguments,call.name).getString("id"))
            },
            tools=turn.sources.tools(context,catalog.tools) + (JournalTurn.PLAN to planner),
            availableTools = { listOf(JournalTurn.PLAN) + catalog.available() })
    }
}
